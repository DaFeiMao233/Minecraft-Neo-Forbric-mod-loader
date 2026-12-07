package net.forbric.kernel.runtime;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Consumer;

import net.forbric.kernel.boot.MixedModInventory;
import net.forbric.kernel.boot.MixedModSession;
import net.forbric.kernel.util.ForbricLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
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

	@FunctionalInterface
	private interface BlockListener {
		void accept(MixedModSession session, MixedModSession.BlockContext block, Consumer<String> execute);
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
		bus.addListener(EventPriority.LOWEST, false, PlayerEvent.PlayerRespawnEvent.class, event -> {
			if (event.getEntity() instanceof ServerPlayer player) playerRespawned(player);
		});
		bus.addListener(EventPriority.LOWEST, false, BlockEvent.EntityPlaceEvent.class, event -> {
			if (event.getEntity() instanceof ServerPlayer player) {
				blockHook(player, event.getPos(), event.getPlacedBlock(), MixedModSession::blockPlaced);
			}
		});
		bus.addListener(EventPriority.LOWEST, false, BlockEvent.BreakEvent.class, event -> {
			if (event.getPlayer() instanceof ServerPlayer player) {
				blockHook(player, event.getPos(), event.getState(), MixedModSession::blockBroken);
			}
		});
		bus.addListener(EventPriority.LOWEST, false, PlayerInteractEvent.RightClickBlock.class, event -> {
			if (event.getHand() == InteractionHand.MAIN_HAND && event.getEntity() instanceof ServerPlayer player) {
				BlockPos position = event.getPos();
				blockHook(player, position, player.level().getBlockState(position), MixedModSession::blockUsed);
			}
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

	private void playerRespawned(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		World world = server == null ? null : worlds.get(server);
		if (world == null || !server.isSameThread()) return;
		world.session.playerRespawned(command -> execute(server, player, command, false));
	}

	private void blockHook(ServerPlayer player, BlockPos position, BlockState state, BlockListener listener) {
		MinecraftServer server = player.level().getServer();
		World world = server == null ? null : worlds.get(server);
		if (world == null || !server.isSameThread()) return;
		Map<String, String> properties = new HashMap<>();
		for (Property<?> property : state.getProperties()) {
			properties.put(property.getName(), propertyName(state, property));
		}
		var block = new MixedModSession.BlockContext(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), properties);
		Vec3 origin = Vec3.atCenterOf(position);
		listener.accept(world.session, block, command -> execute(server, player, origin, command, false));
	}

	private static <T extends Comparable<T>> String propertyName(BlockState state, Property<T> property) {
		return property.getName(state.getValue(property));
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
		execute(server, player, player == null ? null : player.position(), command, quiet);
	}

	private static void execute(MinecraftServer server, ServerPlayer player, Vec3 origin, String command, boolean quiet) {
		boolean[] successful = {false};
		var source = server.createCommandSourceStack();
		if (player != null) {
			source = source.withEntity(player).withLevel(player.level()).withPosition(origin)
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
