package net.forbric.kernel.boot;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

import net.forbric.kernel.boot.MixedModInventory.Activation;
import net.forbric.kernel.boot.MixedModInventory.Failure;
import net.forbric.kernel.boot.WorldBridgeManifest.Action;
import net.forbric.kernel.boot.WorldBridgeManifest.Hook;
import net.forbric.kernel.util.Caught;

public final class MixedModSession {
	private static final int TICK_COMMAND_BUDGET = 256;

	public record Row(Path path, String id, String blockedBy, long applied, long failed, String lastError) { }

	public record BlockContext(String id, Map<String, String> properties) {
		public BlockContext {
			properties = Map.copyOf(properties);
		}
	}

	record Binding(Path path, WorldBridgeManifest manifest) { }

	private enum State { NEW, STARTING, RUNNING, STOPPING, STOPPED }

	private static final class Pack {
		final Binding binding;
		final int index;
		final Set<Pack> predecessors = new LinkedHashSet<>();
		final Set<Pack> dependents = new LinkedHashSet<>();
		Scheduled scheduled;
		long lastTick;
		String blockedBy = "";
		long applied;
		long failed;
		String lastError = "";

		Pack(Binding binding, int index) {
			this.binding = binding;
			this.index = index;
		}

		String id() {
			return binding.manifest().id();
		}

		List<Action> actions(Hook hook) {
			return binding.manifest().actions(hook);
		}

		void block(String reason) {
			if (blockedBy.isEmpty()) blockedBy = reason;
		}
	}

	private record Scheduled(Pack pack, long due, int order) { }

	private final List<Pack> packs;
	private final Map<Hook, List<Pack>> listeners = new EnumMap<>(Hook.class);
	private final Set<UUID> players = new LinkedHashSet<>();
	private final TreeSet<Scheduled> schedule = new TreeSet<>(Comparator.comparingLong(Scheduled::due)
			.thenComparingInt(Scheduled::order));
	private State state = State.NEW;
	private long tick;
	private long revision;

	MixedModSession(List<Binding> bindings, Set<String> nativeMods) {
		packs = new ArrayList<>(bindings.size());
		for (Binding binding : bindings) packs.add(new Pack(binding, packs.size()));
		List<Pack> order = orderPacks(nativeMods);
		for (Hook hook : Hook.values()) {
			if (hook == Hook.TICK) continue;
			List<Pack> listening = order.stream().filter(pack -> !pack.actions(hook).isEmpty()).toList();
			listeners.put(hook, hook == Hook.STOP ? listening.reversed() : listening);
		}
		for (int i = 0; i < order.size(); i++) {
			Pack pack = order.get(i);
			int every = pack.binding.manifest().tickEvery();
			if (every > 0) schedule(pack, every, i);
		}
	}

	public List<Activation> start(Consumer<String> execute) {
		if (state != State.NEW) return List.of();
		state = State.STARTING;
		try {
			return dispatch(Hook.START, execute);
		} finally {
			state = State.RUNNING;
		}
	}

	public void playerJoined(UUID player, Consumer<String> execute) {
		if (state == State.RUNNING && players.add(player)) dispatch(Hook.JOIN, execute);
	}

	public void playerLeft(UUID player, Consumer<String> execute) {
		if (state == State.RUNNING && players.remove(player)) dispatch(Hook.LEAVE, execute);
	}

	public void playerRespawned(Consumer<String> execute) {
		if (state == State.RUNNING) dispatch(Hook.RESPAWN, execute);
	}

	public void blockPlaced(BlockContext block, Consumer<String> execute) {
		if (state == State.RUNNING) dispatch(Hook.BLOCK_PLACE, block, execute);
	}

	public void blockBroken(BlockContext block, Consumer<String> execute) {
		if (state == State.RUNNING) dispatch(Hook.BLOCK_BREAK, block, execute);
	}

	public void blockUsed(BlockContext block, Consumer<String> execute) {
		if (state == State.RUNNING) dispatch(Hook.BLOCK_USE, block, execute);
	}

	public void tick(Consumer<String> execute) {
		if (state != State.RUNNING || schedule.isEmpty()) return;
		tick++;
		int budget = TICK_COMMAND_BUDGET;
		while (budget > 0 && !schedule.isEmpty()) {
			Scheduled next = schedule.first();
			if (next.due() > tick) return;
			Scheduled prerequisite;
			while ((prerequisite = pendingPrerequisite(next)) != null) next = prerequisite;
			Pack pack = next.pack();
			int commands = pack.actions(Hook.TICK).size();
			if (commands > budget) return;
			schedule.remove(next);
			pack.scheduled = null;
			run(pack, Hook.TICK, null, execute);
			pack.lastTick = tick;
			budget -= commands;
			if (state != State.RUNNING) return;
			schedule(pack, tick + pack.binding.manifest().tickEvery(), next.order());
		}
	}

	private void schedule(Pack pack, long due, int order) {
		pack.scheduled = new Scheduled(pack, due, order);
		schedule.add(pack.scheduled);
	}

	private Scheduled pendingPrerequisite(Scheduled next) {
		if (next.pack().predecessors.isEmpty()) return null;
		var todo = new ArrayDeque<>(next.pack().predecessors);
		var seen = new HashSet<Pack>();
		Scheduled first = null;
		while (!todo.isEmpty()) {
			Pack pack = todo.remove();
			if (!seen.add(pack)) continue;
			Scheduled candidate = pack.scheduled;
			if (candidate != null && candidate.due() <= tick && pack.lastTick < next.due()
					&& (first == null || candidate.order() < first.order())) {
				first = candidate;
			}
			todo.addAll(pack.predecessors);
		}
		return first;
	}

	public List<Activation> stop(Consumer<String> execute, Function<UUID, Consumer<String>> playerSource) {
		if (state != State.RUNNING) return List.of();
		state = State.STOPPING;
		try {
			if (!listeners.get(Hook.LEAVE).isEmpty()) {
				for (UUID player : players) {
					Consumer<String> playerCommand = playerSource.apply(player);
					if (playerCommand != null) dispatch(Hook.LEAVE, playerCommand);
				}
			}
			return dispatch(Hook.STOP, execute);
		} finally {
			players.clear();
			schedule.clear();
			state = State.STOPPED;
		}
	}

	public boolean hasTickHooks() {
		return !schedule.isEmpty();
	}

	boolean stopped() {
		return state == State.STOPPED;
	}

	boolean running() {
		return state == State.RUNNING;
	}

	public long revision() {
		return revision;
	}

	public List<Row> snapshot() {
		return packs.stream().map(pack -> new Row(pack.binding.path(), pack.id(), pack.blockedBy, pack.applied,
				pack.failed, pack.lastError)).toList();
	}

	private List<Activation> dispatch(Hook hook, Consumer<String> execute) {
		return dispatch(hook, null, execute);
	}

	private List<Activation> dispatch(Hook hook, BlockContext block, Consumer<String> execute) {
		var results = new ArrayList<Activation>();
		for (Pack pack : listeners.get(hook)) results.add(run(pack, hook, block, execute));
		return List.copyOf(results);
	}

	private Activation run(Pack pack, Hook hook, BlockContext block, Consumer<String> execute) {
		List<Action> actions = pack.actions(hook);
		int applied = 0;
		List<Failure> failures = new ArrayList<>();
		for (int i = 0; i < actions.size(); i++) {
			Action action = actions.get(i);
			if (!action.appliesTo(block)) continue;
			try {
				execute.accept(action.command());
				applied++;
			} catch (RuntimeException e) {
				Caught.expected(e);
				String detail = e.toString();
				if (detail.length() > 512) detail = detail.substring(0, 512);
				failures.add(new Failure(i + 1, detail));
				pack.lastError = hook.key + "[" + (i + 1) + "]: " + detail;
			}
		}
		pack.applied += applied;
		pack.failed += failures.size();
		if (applied != 0 || !failures.isEmpty()) revision++;
		return new Activation(pack.binding.path(), applied, failures);
	}

	private List<Pack> orderPacks(Set<String> nativeMods) {
		Map<String, Pack> byId = new LinkedHashMap<>();
		for (Pack pack : packs) {
			if (pack.id().isEmpty()) continue;
			Pack other = byId.putIfAbsent(pack.id(), pack);
			if (other != null) {
				String reason = "duplicate bridge id: " + pack.id();
				other.block(reason);
				pack.block(reason);
			}
		}
		for (Pack pack : packs) {
			for (String requirement : pack.binding.manifest().requires()) {
				if (requirement.indexOf(':') >= 0) {
					if (!nativeMods.contains(requirement)) pack.block("missing native mod: " + requirement);
				} else {
					Pack predecessor = byId.get(requirement);
					if (predecessor == null) pack.block("missing bridge: " + requirement);
					else link(predecessor, pack);
				}
			}
		}
		propagateBlocked();
		List<Pack> hardOrder = topologicalOrder();
		Set<Pack> sorted = new HashSet<>(hardOrder);
		for (Pack pack : packs) {
			if (!sorted.contains(pack)) pack.block("required dependency cycle or dependent of a cycle");
		}
		boolean addedPreference = false;
		for (Pack pack : packs) {
			if (!pack.blockedBy.isEmpty()) continue;
			for (String preference : pack.binding.manifest().loadAfter()) {
				Pack predecessor = byId.get(preference);
				if (predecessor == null || !predecessor.blockedBy.isEmpty() || pack.predecessors.contains(predecessor)) continue;
				if (!reachable(pack, predecessor)) {
					link(predecessor, pack);
					addedPreference = true;
				}
			}
		}
		return addedPreference ? topologicalOrder() : hardOrder;
	}

	private static void link(Pack predecessor, Pack pack) {
		pack.predecessors.add(predecessor);
		predecessor.dependents.add(pack);
	}

	private void propagateBlocked() {
		var blocked = new ArrayDeque<Pack>();
		for (Pack pack : packs) if (!pack.blockedBy.isEmpty()) blocked.add(pack);
		while (!blocked.isEmpty()) {
			Pack failed = blocked.remove();
			for (Pack dependent : failed.dependents) {
				if (!dependent.blockedBy.isEmpty()) continue;
				dependent.block("blocked dependency: " + failed.id());
				blocked.add(dependent);
			}
		}
	}

	private List<Pack> topologicalOrder() {
		var remaining = new HashMap<Pack, Integer>();
		var ready = new PriorityQueue<Pack>(Comparator.comparingInt(pack -> pack.index));
		for (Pack pack : packs) {
			if (!pack.blockedBy.isEmpty()) continue;
			int count = pack.predecessors.size();
			remaining.put(pack, count);
			if (count == 0) ready.add(pack);
		}
		var order = new ArrayList<Pack>();
		while (!ready.isEmpty()) {
			Pack pack = ready.remove();
			order.add(pack);
			for (Pack dependent : pack.dependents) {
				if (!dependent.blockedBy.isEmpty()) continue;
				if (remaining.computeIfPresent(dependent, (unused, count) -> count - 1) == 0) ready.add(dependent);
			}
		}
		return order;
	}

	private static boolean reachable(Pack start, Pack target) {
		var todo = new ArrayDeque<Pack>();
		var seen = new HashSet<Pack>();
		todo.add(start);
		while (!todo.isEmpty()) {
			Pack current = todo.remove();
			if (current == target) return true;
			if (!seen.add(current)) continue;
			for (Pack dependent : current.dependents) {
				if (dependent.blockedBy.isEmpty()) todo.add(dependent);
			}
		}
		return false;
	}
}
