package net.forbric.kernel.boot;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

import com.electronwill.nightconfig.core.Config;

import net.forbric.kernel.boot.WorldBridgeManifest.Action;
import net.forbric.kernel.boot.WorldBridgeManifest.Hook;

final class MiniWorldBridge {
	enum Format {
		ADDON("miniworld.addon.json"), PLUGIN("miniworld.plugin.json");

		final String descriptor;
		final String suffix;

		Format(String descriptor) {
			this.descriptor = descriptor;
			this.suffix = "." + descriptor;
		}
	}

	private static final Set<String> ROOT_FIELDS = Set.of("schemaVersion", "id", "requires", "loadAfter", "mappings", "events");
	private static final Set<String> PLUGIN_FIELDS = Set.of("schemaVersion", "id", "requires", "loadAfter", "mappings", "events", "plugins");
	private static final Set<String> MODULE_FIELDS = Set.of("id", "mappings", "events");
	private static final Set<String> TICK_FIELDS = Set.of("every", "actions");
	private static final int MAX_MODULES = 32;
	private static final Map<String, Hook> EVENTS = Map.ofEntries(
			Map.entry("Game.Start", Hook.START), Map.entry("Game.End", Hook.STOP),
			Map.entry("Game.AnyPlayer.EnterGame", Hook.JOIN), Map.entry("Player.EnterGame", Hook.JOIN),
			Map.entry("Game.AnyPlayer.LeaveGame", Hook.LEAVE), Map.entry("Player.LeaveGame", Hook.LEAVE),
			Map.entry("Game.RunTime", Hook.TICK), Map.entry("Player.Revive", Hook.RESPAWN),
			Map.entry("Block.PlaceBy", Hook.BLOCK_PLACE), Map.entry("Block.DestroyBy", Hook.BLOCK_BREAK),
			Map.entry("Player.ClickBlock", Hook.BLOCK_USE));

	private final Map<Hook, List<Action>> hooks = new EnumMap<>(Hook.class);
	private final ZipFile archive;
	private int tickEvery;

	private MiniWorldBridge(ZipFile archive) {
		this.archive = archive;
	}

	static WorldBridgeManifest read(InputStream input, ZipFile archive, Format format) throws IOException {
		Config root = WorldBridgeManifest.readJson(input, format.descriptor);
		fields(root, format.descriptor, format == Format.PLUGIN ? PLUGIN_FIELDS : ROOT_FIELDS);
		if (!Integer.valueOf(1).equals(root.get("schemaVersion"))) {
			throw new IOException("Mini World schemaVersion must be 1");
		}
		String id = WorldBridgeManifest.readId(root);
		List<String> requires = WorldBridgeManifest.references(root, "requires", true);
		List<String> loadAfter = WorldBridgeManifest.references(root, "loadAfter", false);
		var bridge = new MiniWorldBridge(archive);
		var mappings = MiniWorldActions.Mappings.empty().extend(root, id);
		bridge.readEvents(root, mappings, id);
		if (format == Format.PLUGIN) bridge.readModules(root, mappings, id);
		if (bridge.hooks.isEmpty()) throw new IOException("Mini World package requires at least one event");
		return new WorldBridgeManifest(id, requires, loadAfter, bridge.hooks, bridge.tickEvery);
	}

	private void readModules(Config root, MiniWorldActions.Mappings mappings, String pack) throws IOException {
		if (!(root.get("plugins") instanceof List<?> modules) || modules.isEmpty() || modules.size() > MAX_MODULES) {
			throw new IOException("plugins must contain 1 to " + MAX_MODULES + " modules");
		}
		var ids = new HashSet<String>();
		for (Object module : modules) {
			if (!(module instanceof Config config)) throw new IOException("plugins entries must be objects");
			fields(config, pack + ".plugins", MODULE_FIELDS);
			String id = WorldBridgeManifest.readId(config);
			if (!ids.add(id)) throw new IOException("duplicate Mini World plugin id: " + id);
			String scope = pack + "/" + id;
			readEvents(config, mappings.extend(config, scope), scope);
		}
	}

	private void readEvents(Config config, MiniWorldActions.Mappings mappings, String scope) throws IOException {
		if (!config.contains("events")) return;
		if (!(config.get("events") instanceof Config events)) throw new IOException(scope + ".events must be an object");
		var seen = EnumSet.noneOf(Hook.class);
		for (var entry : events.valueMap().entrySet()) {
			String name = entry.getKey();
			String context = scope + "." + name;
			Hook hook = EVENTS.get(name);
			if (hook == null) throw new IOException("unknown Mini World event: " + name);
			if (!seen.add(hook)) throw new IOException(context + " duplicates another name for the same hook");
			Object raw = hook == Hook.TICK ? readTimer(entry.getValue(), context) : entry.getValue();
			if (!(raw instanceof List<?> actions) || actions.isEmpty() || actions.size() > WorldBridgeManifest.MAX_COMMANDS) {
				throw new IOException(context + " must contain 1 to " + WorldBridgeManifest.MAX_COMMANDS + " actions");
			}
			var commands = new ArrayList<Action>();
			for (int i = 0; i < actions.size(); i++) {
				String source = context + "[" + (i + 1) + "]";
				if (!(actions.get(i) instanceof Config action)) throw new IOException(source + " must be an action object");
				MiniWorldActions.compile(action, hook, mappings, archive, commands, source);
			}
			merge(hook, commands, context);
		}
	}

	private Object readTimer(Object value, String context) throws IOException {
		if (!(value instanceof Config timer)) throw new IOException(context + " must be an object");
		fields(timer, context, TICK_FIELDS);
		if (!(timer.get("every") instanceof Integer every) || every < 1 || every > WorldBridgeManifest.MAX_TICK_INTERVAL) {
			throw new IOException(context + ".every must be between 1 and " + WorldBridgeManifest.MAX_TICK_INTERVAL);
		}
		if (tickEvery != 0 && tickEvery != every) throw new IOException(context + " must use the same interval throughout the package");
		tickEvery = every;
		return timer.get("actions");
	}

	private void merge(Hook hook, List<Action> commands, String context) throws IOException {
		List<Action> existing = hooks.getOrDefault(hook, List.of());
		if (existing.size() + commands.size() > WorldBridgeManifest.MAX_COMMANDS) {
			throw new IOException(context + " exceeds " + WorldBridgeManifest.MAX_COMMANDS + " commands in the combined hook");
		}
		var combined = new ArrayList<Action>(existing.size() + commands.size());
		if (hook == Hook.STOP) combined.addAll(commands);
		combined.addAll(existing);
		if (hook != Hook.STOP) combined.addAll(commands);
		hooks.put(hook, List.copyOf(combined));
	}

	static void fields(Config config, String context, Set<String> fields) throws IOException {
		for (String key : config.valueMap().keySet()) {
			if (!fields.contains(key)) throw new IOException(context + " has unknown field: " + key);
		}
	}
}
