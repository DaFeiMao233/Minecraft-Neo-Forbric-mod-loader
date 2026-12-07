package net.forbric.kernel.boot;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import com.electronwill.nightconfig.core.Config;

import net.forbric.kernel.boot.WorldBridgeManifest.Action;
import net.forbric.kernel.boot.WorldBridgeManifest.BlockCondition;
import net.forbric.kernel.boot.WorldBridgeManifest.Hook;
import net.forbric.kernel.soak.SoakJson;

final class MiniWorldActions {
	private static final String RESOURCE_ID = "[a-z0-9_.-]+:[a-z0-9_./-]+";
	private static final Pattern RESOURCE = Pattern.compile(RESOURCE_ID);
	private static final Pattern BLOCK_STATE = Pattern.compile(RESOURCE_ID
			+ "(?:\\[[a-z0-9_]+=[a-z0-9_-]+(?:,[a-z0-9_]+=[a-z0-9_-]+)*\\])?");
	private static final Pattern ALIAS = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
	private static final Pattern TAG = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
	private static final Pattern SCORE = Pattern.compile("[A-Za-z0-9_.-]{1,16}");
	private static final Pattern COORDINATE = Pattern.compile("[~^](?:-?(?:[0-9]{1,8}(?:\\.[0-9]{1,6})?|\\.[0-9]{1,6}))?");
	private static final Set<String> WEATHER = Set.of("clear", "rain", "thunder");
	private static final Set<String> TIMES = Set.of("day", "noon", "night", "midnight");

	private enum ResourceType {
		BLOCK("blocks"), ITEM("items"), ENTITY("entities"), EFFECT("effects"), SOUND("sounds"),
		PARTICLE("particles"), RECIPE("recipes"), STRUCTURE("structures"), DIMENSION("dimensions");

		final String key;

		ResourceType(String key) {
			this.key = key;
		}

		boolean accepts(String value) {
			return value.length() <= 256 && (this == BLOCK ? BLOCK_STATE : RESOURCE).matcher(value).matches();
		}
	}

	record Mappings(Map<ResourceType, Map<String, String>> groups) {
		static Mappings empty() {
			return new Mappings(Map.of());
		}

		Mappings extend(Config owner, String context) throws IOException {
			if (!owner.contains("mappings")) return this;
			if (!(owner.get("mappings") instanceof Config mappings)) throw new IOException(context + ".mappings must be an object");
			Map<ResourceType, Map<String, String>> extended = new EnumMap<>(ResourceType.class);
			extended.putAll(groups);
			for (ResourceType type : ResourceType.values()) {
				if (!mappings.contains(type.key)) continue;
				if (!(mappings.get(type.key) instanceof Config group)) throw new IOException(context + ".mappings." + type.key + " must be an object");
				var aliases = new HashMap<>(groups.getOrDefault(type, Map.of()));
				for (var entry : group.valueMap().entrySet()) {
					if (!ALIAS.matcher(entry.getKey()).matches() || !(entry.getValue() instanceof String id) || !type.accepts(id)) {
						throw new IOException(context + ".mappings." + type.key + " has invalid alias or resource: " + entry.getKey());
					}
					aliases.put(entry.getKey(), id);
				}
				extended.put(type, Map.copyOf(aliases));
			}
			for (String group : mappings.valueMap().keySet()) {
				boolean known = false;
				for (ResourceType type : ResourceType.values()) if (type.key.equals(group)) known = true;
				if (!known) throw new IOException(context + ".mappings has unknown resource group: " + group);
			}
			return new Mappings(Map.copyOf(extended));
		}

		private String resolve(ResourceType type, Object value, String context) throws IOException {
			if (value instanceof String direct && type.accepts(direct)) return direct;
			String alias;
			if (value instanceof Integer number && number >= 0) alias = number.toString();
			else if (value instanceof String name && ALIAS.matcher(name).matches()) alias = name;
			else throw new IOException(context + " must be a resource ID or mapping alias");
			String id = groups.getOrDefault(type, Map.of()).get(alias);
			if (id == null) throw new IOException(context + " has no mapping for " + alias + " in " + type.key);
			return id;
		}
	}

	static void compile(Config config, Hook hook, Mappings mappings, ZipFile archive, List<Action> out, String source) throws IOException {
		var fields = new MiniWorldActions(config, hook, mappings, source);
		String name = fields.string("action");
		BlockCondition condition = fields.blockCondition();
		String prefix = fields.dimensionPrefix();
		List<String> lines;
		if (name.equals("function")) {
			String path = fields.string("path");
			lines = new ArrayList<>();
			WorldBridgeManifest.readFunction(lines, archive, path);
		} else {
			lines = List.of(fields.command(name));
		}
		fields.finish();
		if (out.size() + lines.size() > WorldBridgeManifest.MAX_COMMANDS) {
			throw new IOException(source + " exceeds " + WorldBridgeManifest.MAX_COMMANDS + " expanded commands");
		}
		for (String line : lines) {
			if (!prefix.isEmpty() && line.startsWith("/")) line = line.substring(1);
			out.add(new Action(WorldBridgeManifest.validateCommand(prefix + line, source), condition));
		}
	}

	private final Config config;
	private final Hook hook;
	private final Mappings mappings;
	private final String source;
	private final Set<String> consumed = new HashSet<>();

	private MiniWorldActions(Config config, Hook hook, Mappings mappings, String source) {
		this.config = config;
		this.hook = hook;
		this.mappings = mappings;
		this.source = source;
	}

	private String command(String name) throws IOException {
		return switch (name) {
			case "setBlock" -> "setblock " + blockPosition("at") + " " + resource("block", ResourceType.BLOCK);
			case "removeBlock" -> "setblock " + blockPosition("at") + " minecraft:air";
			case "fillBlocks" -> "fill " + blockPosition("from") + " " + blockPosition("to") + " " + resource("block", ResourceType.BLOCK);
			case "spawnEntity" -> "summon " + resource("entity", ResourceType.ENTITY) + " " + position("at");
			case "loadStructure" -> "place template " + resource("structure", ResourceType.STRUCTURE) + " " + blockPosition("at");
			case "giveItem" -> "give " + target() + " " + resource("item", ResourceType.ITEM) + " " + integer("count", 1, 1, 1024);
			case "clearItem" -> "clear " + target() + " " + resource("item", ResourceType.ITEM)
					+ (config.contains("count") ? " " + integer("count", 0, 0, Integer.MAX_VALUE) : "");
			case "applyEffect" -> "effect give " + target() + " " + resource("effect", ResourceType.EFFECT)
					+ " " + integer("seconds", 30, 1, 1_000_000) + " " + integer("amplifier", 0, 0, 255);
			case "clearEffect" -> "effect clear " + target() + " " + resource("effect", ResourceType.EFFECT);
			case "unlockRecipe" -> "recipe give " + target() + " " + resource("recipe", ResourceType.RECIPE);
			case "playSound" -> "playsound " + resource("sound", ResourceType.SOUND) + " master " + target() + " " + optionalPosition();
			case "particle" -> "particle " + resource("particle", ResourceType.PARTICLE) + " " + position("at")
					+ " 0 0 0 0 " + integer("count", 1, 1, 1024) + " normal";
			case "teleport" -> "tp " + target() + " " + position("at");
			case "setWeather" -> "weather " + option("weather", WEATHER);
			case "setTime" -> "time set " + time();
			case "createScore" -> "scoreboard objectives add " + token("objective", SCORE) + " dummy";
			case "removeScore" -> "scoreboard objectives remove " + token("objective", SCORE);
			case "setScore" -> "scoreboard players set " + target() + " " + token("objective", SCORE)
					+ " " + integer("value", null, Integer.MIN_VALUE, Integer.MAX_VALUE);
			case "addScore" -> "scoreboard players add " + target() + " " + token("objective", SCORE)
					+ " " + integer("value", null, 0, Integer.MAX_VALUE);
			case "addTag" -> "tag " + target() + " add " + token("tag", TAG);
			case "removeTag" -> "tag " + target() + " remove " + token("tag", TAG);
			case "title" -> "title " + target() + " title " + text();
			case "message" -> "tellraw " + target() + " " + text();
			case "broadcast" -> "tellraw @a " + text();
			default -> throw new IOException(source + " has unknown Mini World action: " + name);
		};
	}

	private BlockCondition blockCondition() throws IOException {
		if (!config.contains("ifBlock")) return null;
		if (hook != Hook.BLOCK_PLACE && hook != Hook.BLOCK_BREAK && hook != Hook.BLOCK_USE) {
			throw new IOException(source + ".ifBlock is only valid for block events");
		}
		String block = resource("ifBlock", ResourceType.BLOCK);
		int start = block.indexOf('[');
		if (start < 0) return new BlockCondition(block, Map.of());
		var properties = new HashMap<String, String>();
		for (String pair : block.substring(start + 1, block.length() - 1).split(",")) {
			int separator = pair.indexOf('=');
			String key = pair.substring(0, separator);
			if (properties.putIfAbsent(key, pair.substring(separator + 1)) != null) {
				throw new IOException(source + ".ifBlock repeats property " + key);
			}
		}
		return new BlockCondition(block.substring(0, start), properties);
	}

	private String dimensionPrefix() throws IOException {
		if (!config.contains("dimension")) return "";
		return "execute in " + resource("dimension", ResourceType.DIMENSION) + " run ";
	}

	private String resource(String key, ResourceType type) throws IOException {
		return mappings.resolve(type, read(key), source + "." + key);
	}

	private String target() throws IOException {
		boolean player = hook == Hook.JOIN || hook == Hook.LEAVE || hook == Hook.RESPAWN
				|| hook == Hook.BLOCK_PLACE || hook == Hook.BLOCK_BREAK || hook == Hook.BLOCK_USE;
		if (!config.contains("target")) return player ? "@s" : "@a";
		String name = string("target");
		return switch (name) {
			case "all" -> "@a";
			case "nearest" -> "@p";
			case "self" -> {
				if (!player) throw new IOException(source + ".target self requires a player event");
				yield "@s";
			}
			default -> throw new IOException(source + ".target must be self, all, or nearest");
		};
	}

	private String optionalPosition() throws IOException {
		return config.contains("at") ? position("at") : "~ ~ ~";
	}

	private String blockPosition(String key) throws IOException {
		return position(key, true);
	}

	private String position(String key) throws IOException {
		return position(key, false);
	}

	private String position(String key, boolean block) throws IOException {
		if (!(read(key) instanceof List<?> coordinates) || coordinates.size() != 3) {
			throw new IOException(source + "." + key + " must contain three coordinates");
		}
		var values = new ArrayList<String>(3);
		int local = 0;
		for (Object coordinate : coordinates) {
			if (coordinate instanceof Number value && Double.isFinite(value.doubleValue()) && Math.abs(value.doubleValue()) <= 30_000_000) {
				var absolute = new BigDecimal(value.toString()).stripTrailingZeros();
				if (block && absolute.scale() > 0) throw new IOException(source + "." + key + " needs integer absolute block coordinates");
				values.add(absolute.toPlainString());
			} else if (coordinate instanceof String value && COORDINATE.matcher(value).matches()) {
				if (value.startsWith("^")) local++;
				values.add(value);
			} else {
				throw new IOException(source + "." + key + " has an invalid coordinate");
			}
		}
		if (local != 0 && local != 3) throw new IOException(source + "." + key + " cannot mix local and world coordinates");
		return String.join(" ", values);
	}

	private String time() throws IOException {
		Object value = read("time");
		if (value instanceof Integer ticks && ticks >= 0) return ticks.toString();
		if (value instanceof String preset && TIMES.contains(preset)) return preset;
		throw new IOException(source + ".time must be a non-negative tick count or day, noon, night, midnight");
	}

	private String option(String key, Set<String> values) throws IOException {
		String value = string(key);
		if (!values.contains(value)) throw new IOException(source + "." + key + " has invalid option: " + value);
		return value;
	}

	private String token(String key, Pattern format) throws IOException {
		String value = string(key);
		if (!format.matcher(value).matches()) throw new IOException(source + "." + key + " has invalid characters or length");
		return value;
	}

	private String text() throws IOException {
		String value = string("text");
		if (value.length() > 256) throw new IOException(source + ".text exceeds 256 characters");
		return SoakJson.encode(Map.of("text", value));
	}

	private String string(String key) throws IOException {
		if (read(key) instanceof String text && !text.isBlank()) return text;
		throw new IOException(source + "." + key + " must be a non-empty string");
	}

	private int integer(String key, Integer fallback, int min, int max) throws IOException {
		if (fallback != null && !config.contains(key)) return fallback;
		if (read(key) instanceof Integer count && count >= min && count <= max) return count;
		throw new IOException(source + "." + key + " must be an integer between " + min + " and " + max);
	}

	private Object read(String key) {
		consumed.add(key);
		return config.get(key);
	}

	private void finish() throws IOException {
		MiniWorldBridge.fields(config, source, consumed);
	}
}
