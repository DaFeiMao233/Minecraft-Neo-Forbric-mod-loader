package net.forbric.kernel.boot;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.json.JsonParser;

record WorldBridgeManifest(String id, List<String> requires, List<String> loadAfter,
		Map<Hook, List<Action>> hooks, int tickEvery) {
	private static final int MAX_MANIFEST_BYTES = 16 * 1024;
	private static final int MAX_FUNCTION_BYTES = 64 * 1024;
	static final int MAX_COMMANDS = 64;
	private static final int MAX_COMMAND_LENGTH = 1024;
	static final int MAX_TICK_INTERVAL = 72_000;
	private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_.-]{0,63}");
	private static final Pattern NATIVE_ID = Pattern.compile("(?:fabric|neoforge):[a-z0-9_][a-z0-9_.-]{0,63}");
	private static final Pattern FUNCTION_NAME = Pattern.compile("[A-Za-z0-9_./-]{1,240}\\.mcfunction");

	enum Hook {
		START("onWorldReady"), STOP("onWorldStop"), JOIN("onPlayerJoin"), LEAVE("onPlayerLeave"), TICK("onTick"),
		RESPAWN("onPlayerRespawn"), BLOCK_PLACE("onBlockPlace"), BLOCK_BREAK("onBlockBreak"), BLOCK_USE("onBlockUse");

		final String key;

		Hook(String key) {
			this.key = key;
		}
	}

	record Action(String command, BlockCondition condition) {
		boolean appliesTo(MixedModSession.BlockContext block) {
			return condition == null || condition.matches(block);
		}
	}

	record BlockCondition(String id, Map<String, String> properties) {
		BlockCondition {
			properties = Map.copyOf(properties);
		}

		boolean matches(MixedModSession.BlockContext block) {
			return block != null && id.equals(block.id()) && block.properties().entrySet().containsAll(properties.entrySet());
		}
	}

	WorldBridgeManifest {
		requires = List.copyOf(requires);
		loadAfter = List.copyOf(loadAfter);
		hooks = Map.copyOf(hooks);
	}

	List<Action> actions(Hook hook) {
		return hooks.getOrDefault(hook, List.of());
	}

	List<String> commands(Hook hook) {
		return actions(hook).stream().map(Action::command).toList();
	}

	static WorldBridgeManifest read(InputStream input, ZipFile archive) throws IOException {
		Config config = readJson(input, MixedModInventory.WORLD_MANIFEST);
		Object version = config.get("schemaVersion");
		if (Integer.valueOf(1).equals(version)) {
			var start = commands(config.get(Hook.START.key), Hook.START.key, null);
			return new WorldBridgeManifest("", List.of(), List.of(), Map.of(Hook.START, start), 0);
		}
		if (!Integer.valueOf(2).equals(version)) throw new IOException("schemaVersion must be 1 or 2");
		String id = readId(config);
		Map<Hook, List<Action>> hooks = new EnumMap<>(Hook.class);
		for (Hook hook : Hook.values()) {
			if (hook != Hook.TICK && config.contains(hook.key)) {
				hooks.put(hook, commands(config.get(hook.key), hook.key, archive));
			}
		}
		int tickEvery = 0;
		if (config.contains(Hook.TICK.key)) {
			if (!(config.get(Hook.TICK.key) instanceof Config tick) || !(tick.get("every") instanceof Integer every)
					|| every < 1 || every > MAX_TICK_INTERVAL) {
				throw new IOException("onTick.every must be between 1 and " + MAX_TICK_INTERVAL);
			}
			tickEvery = every;
			hooks.put(Hook.TICK, commands(tick.get("commands"), "onTick.commands", archive));
		}
		if (hooks.isEmpty()) throw new IOException("at least one world hook is required");
		return new WorldBridgeManifest(id, references(config, "requires", true), references(config, "loadAfter", false), hooks, tickEvery);
	}

	static Config readJson(InputStream input, String source) throws IOException {
		String text = readText(input, MAX_MANIFEST_BYTES, source);
		try {
			return new JsonParser().setEmptyDataAccepted(false).setTrailingDataAccepted(false).parse(new StringReader(text));
		} catch (RuntimeException | StackOverflowError e) {
			throw new IOException("invalid " + source, e);
		}
	}

	static String readId(Config config) throws IOException {
		if (!(config.get("id") instanceof String id) || !ID.matcher(id).matches()) {
			throw new IOException("id must be a lower-case bridge identifier");
		}
		return id;
	}

	static List<String> references(Config config, String key, boolean acceptNative) throws IOException {
		if (!config.contains(key)) return List.of();
		if (!(config.get(key) instanceof List<?> values) || values.size() > MAX_COMMANDS) {
			throw new IOException(key + " must be an array of at most " + MAX_COMMANDS + " identifiers");
		}
		var result = new LinkedHashSet<String>();
		for (Object value : values) {
			if (!(value instanceof String id) || !(ID.matcher(id).matches() || (acceptNative && NATIVE_ID.matcher(id).matches()))) {
				throw new IOException(key + " contains an invalid identifier");
			}
			result.add(id);
		}
		return List.copyOf(result);
	}

	private static List<Action> commands(Object raw, String key, ZipFile archive) throws IOException {
		if (!(raw instanceof List<?> values) || values.isEmpty() || values.size() > MAX_COMMANDS) {
			throw new IOException(key + " must contain 1 to " + MAX_COMMANDS + " actions");
		}
		var commands = new ArrayList<String>();
		for (Object value : values) {
			if (value instanceof String line) {
				append(commands, line, key);
			} else if (value instanceof Config action && action.size() == 1 && action.get("function") instanceof String path) {
				readFunction(commands, archive, path);
			} else {
				throw new IOException(key + " must contain commands or archive functions");
			}
		}
		return commands.stream().map(command -> new Action(command, null)).toList();
	}

	static void append(List<String> commands, String line, String source) throws IOException {
		if (commands.size() == MAX_COMMANDS) throw new IOException(source + " exceeds " + MAX_COMMANDS + " expanded commands");
		commands.add(validateCommand(line, source));
	}

	static String validateCommand(String line, String source) throws IOException {
		if (line.isBlank() || line.length() > MAX_COMMAND_LENGTH || line.chars().anyMatch(Character::isISOControl)) {
			throw new IOException(source + " contains an invalid or oversized command");
		}
		return line.strip();
	}

	static void readFunction(List<String> commands, ZipFile archive, String path) throws IOException {
		if (archive == null || !FUNCTION_NAME.matcher(path).matches()) throw new IOException("invalid archive function: " + path);
		for (String component : path.split("/", -1)) {
			if (component.isEmpty() || component.equals(".") || component.equals("..")) {
				throw new IOException("invalid archive function: " + path);
			}
		}
		var entry = archive.getEntry(path);
		if (entry == null || entry.isDirectory()) throw new IOException("missing archive function: " + path);
		int before = commands.size();
		try (var input = archive.getInputStream(entry)) {
			for (String line : readText(input, MAX_FUNCTION_BYTES, path).lines().toList()) {
				String stripped = line.strip();
				if (!stripped.isEmpty() && !stripped.startsWith("#")) append(commands, stripped, path);
			}
		}
		if (before == commands.size()) throw new IOException("empty archive function: " + path);
	}

	private static String readText(InputStream input, int maxBytes, String source) throws IOException {
		byte[] bytes = input.readNBytes(maxBytes + 1);
		if (bytes.length > maxBytes) throw new IOException(source + " exceeds " + maxBytes + " bytes");
		return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
	}
}
