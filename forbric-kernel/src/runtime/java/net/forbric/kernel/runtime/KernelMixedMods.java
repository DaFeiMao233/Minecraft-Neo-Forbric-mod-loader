package net.forbric.kernel.runtime;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

import net.forbric.kernel.boot.MixedModInventory;
import net.forbric.kernel.boot.MixedModSession;
import net.forbric.kernel.util.ForbricLog;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

final class KernelMixedMods {
	private static final int REPORT_INTERVAL = 20;

	private static final class World {
		final MixedModInventory inventory;
		final MixedModSession session;
		long publishedRevision;
		int reportTicks;

		World(MixedModInventory inventory, MixedModSession session) {
			this.inventory = inventory;
			this.session = session;
		}

		void publishIfChanged() {
			if (++reportTicks < REPORT_INTERVAL) return;
			reportTicks = 0;
			if (publishedRevision == session.revision()) return;
			inventory.publishReport(session);
			publishedRevision = session.revision();
		}
	}

	private final Map<MinecraftServer, World> worlds = Collections.synchronizedMap(new WeakHashMap<>());

	KernelMixedMods(IEventBus bus) {
		bus.addListener(EventPriority.LOWEST, false, ServerTickEvent.Post.class, event -> tick(event.getServer()));
		bus.addListener(EventPriority.HIGHEST, false, ServerStoppingEvent.class, event -> stop(event.getServer()));
		bus.addListener(EventPriority.LOWEST, false, PlayerEvent.PlayerLoggedInEvent.class, event -> {
			if (event.getEntity() instanceof ServerPlayer player) playerChanged(player, true);
		});
		bus.addListener(EventPriority.LOWEST, false, PlayerEvent.PlayerLoggedOutEvent.class, event -> {
			if (event.getEntity() instanceof ServerPlayer player) playerChanged(player, false);
		});
	}

	void start(MinecraftServer server) {
		MixedModInventory inventory = MixedModInventory.active();
		if (!inventory.hasBridges() || worlds.containsKey(server)) return;
		MixedModSession session = inventory.openWorldWithBuiltins(Set.of("neoforge:neoforge", "neoforge:minecraft"));
		World world = new World(inventory, session);
		worlds.put(server, world);
		logResults("world start", session.start(command -> execute(server, null, command, false)));
		for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) {
			session.playerJoined(player.getUUID(), command -> execute(server, player, command, false));
		}
		for (MixedModSession.Row row : session.snapshot()) {
			if (!row.blockedBy().isEmpty()) {
				ForbricLog.warn("[Forbric/MixedMods] %s: %s", row.path().getFileName(), row.blockedBy());
			}
		}
		inventory.writeReport(session);
		world.publishedRevision = session.revision();
	}

	private void tick(MinecraftServer server) {
		World world = worlds.get(server);
		if (world == null) return;
		if (world.session.hasTickHooks()) world.session.tick(command -> execute(server, null, command, true));
		world.publishIfChanged();
	}

	private void playerChanged(ServerPlayer player, boolean joined) {
		MinecraftServer server = player.level().getServer();
		World world = server == null ? null : worlds.get(server);
		if (world == null) return;
		if (joined) world.session.playerJoined(player.getUUID(), command -> execute(server, player, command, false));
		else world.session.playerLeft(player.getUUID(), command -> execute(server, player, command, false));
	}

	private void stop(MinecraftServer server) {
		World world = worlds.remove(server);
		if (world == null) return;
		try {
			Map<UUID, ServerPlayer> online = new HashMap<>();
			for (ServerPlayer player : server.getPlayerList().getPlayers()) online.put(player.getUUID(), player);
			logResults("world stop", world.session.stop(command -> execute(server, null, command, false), id -> {
				ServerPlayer player = online.get(id);
				return player == null ? null : command -> execute(server, player, command, false);
			}));
		} finally {
			world.inventory.writeReport(world.session);
		}
	}

	private static void execute(MinecraftServer server, ServerPlayer player, String command, boolean quiet) {
		boolean[] successful = {false};
		var source = server.createCommandSourceStack();
		if (player != null) {
			source = source.withEntity(player).withLevel(player.level()).withPosition(player.position())
					.withRotation(player.getRotationVector());
		}
		if (quiet) source = source.withSuppressedOutput();
		server.getCommands().performPrefixedCommand(source.withCallback((success, value) -> successful[0] |= success), command);
		if (!successful[0]) throw new IllegalStateException("server command reported no success");
	}

	private static void logResults(String phase, List<MixedModInventory.Activation> results) {
		for (MixedModInventory.Activation result : results) {
			ForbricLog.info("[Forbric/MixedMods] %s %s: %d applied, %d failed", result.path().getFileName(),
					phase, result.applied(), result.failures().size());
			for (MixedModInventory.Failure failure : result.failures()) {
				ForbricLog.warn("[Forbric/MixedMods] %s command %d: %s", result.path().getFileName(),
						failure.commandIndex(), failure.detail());
			}
		}
	}
}
