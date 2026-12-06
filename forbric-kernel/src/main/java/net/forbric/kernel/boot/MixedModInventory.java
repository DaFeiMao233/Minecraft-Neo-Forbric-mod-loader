/*
 * Copyright 2026 The Forbric Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package net.forbric.kernel.boot;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.json.JsonParser;
import net.forbric.kernel.discovery.ForbricModDiscoverer;
import net.forbric.kernel.util.ForbricLog;

/** Inspects the instance's shared mods directory and prepares declarative world actions. */
public final class MixedModInventory {
	static final String WORLD_MANIFEST = "forbric-world.json";
	private static final String WORLD_SUFFIX = "." + WORLD_MANIFEST;
	private static final int MAX_MANIFEST_BYTES = 16 * 1024;
	private static final int MAX_STUB_BYTES = 64 * 1024;
	private static final int MAX_COMMANDS = 64;
	private static final int MAX_COMMAND_LENGTH = 1024;
	private static final Pattern PHAR_HALT = Pattern.compile("\\b__HALT_COMPILER\\s*\\(\\s*\\)\\s*;", Pattern.CASE_INSENSITIVE);
	private static final MixedModInventory EMPTY = new MixedModInventory(List.of());
	private static volatile MixedModInventory active = EMPTY;

	public enum Kind {
		FABRIC, NEOFORGE, FORGE, QUILT, LITELOADER, RIFT, BUKKIT, POCKETMINE, LEVILAMINA, MINIWORLD
	}

	public enum Status {
		NATIVE_CANDIDATE, WORLD_BRIDGE, ADAPTER_REQUIRED, DISABLED, UNKNOWN, UNREADABLE
	}

	public record Package(Path path, List<Kind> kinds, Status status, List<String> commands, String detail) {
		public Package {
			kinds = List.copyOf(kinds);
			commands = List.copyOf(commands);
		}
	}

	public record Failure(int commandIndex, String detail) { }

	public record Activation(Path path, int applied, List<Failure> failures) {
		public Activation {
			failures = List.copyOf(failures);
		}
	}

	private final List<Package> packages;

	private MixedModInventory(List<Package> packages) {
		this.packages = List.copyOf(packages);
	}

	public List<Package> packages() {
		return packages;
	}

	public static MixedModInventory active() {
		return active;
	}

	static MixedModInventory install(Path modsDir, Set<String> disabled) {
		MixedModInventory inventory;
		try {
			inventory = scan(modsDir, path -> disabled.contains(path.getFileName().toString()));
		} catch (IOException e) {
			ForbricLog.warn("[Forbric/MixedMods] Could not inventory %s: %s", modsDir, e.getMessage());
			inventory = EMPTY;
		}
		active = inventory;
		for (Package entry : inventory.packages()) {
			if (entry.status() == Status.NATIVE_CANDIDATE) continue;
			ForbricLog.info("[Forbric/MixedMods] %s %s: %s (%s)", entry.path().getFileName(), entry.kinds(),
					entry.status(), entry.detail());
		}
		return inventory;
	}

	boolean isBridged(Path path) {
		Path key = path.toAbsolutePath().normalize();
		return packages.stream().anyMatch(entry -> entry.status() == Status.WORLD_BRIDGE
				&& entry.path().toAbsolutePath().normalize().equals(key));
	}

	static MixedModInventory scan(Path modsDir, Predicate<Path> disabled) throws IOException {
		if (!Files.isDirectory(modsDir)) return EMPTY;
		try (var files = Files.list(modsDir)) {
			return new MixedModInventory(files.filter(Files::isRegularFile)
					.filter(path -> !lowerName(path).endsWith(WORLD_SUFFIX)).sorted()
					.map(path -> inspect(path, disabled.test(path))).toList());
		} catch (UncheckedIOException e) {
			throw e.getCause();
		}
	}

	/** Runs each command in the order used by the inventory and records per-package outcomes. */
	public List<Activation> activateWorld(Consumer<String> execute) {
		List<Activation> results = new ArrayList<>();
		for (Package entry : packages) {
			if (entry.status() != Status.WORLD_BRIDGE) continue;
			int applied = 0;
			List<Failure> failures = new ArrayList<>();
			for (int index = 0; index < entry.commands().size(); index++) {
				try {
					execute.accept(entry.commands().get(index));
					applied++;
				} catch (RuntimeException e) {
					failures.add(new Failure(index + 1, e.toString()));
				}
			}
			results.add(new Activation(entry.path(), applied, failures));
		}
		return List.copyOf(results);
	}

	private static Package inspect(Path path, boolean disabled) {
		String name = lowerName(path);
		if (disabled || name.endsWith(".disabled")) {
			return new Package(path, List.of(), Status.DISABLED, List.of(), "switched off by file name");
		}
		Set<Kind> kinds = new LinkedHashSet<>();
		try {
			byte[] head;
			try (InputStream input = Files.newInputStream(path)) {
				head = input.readNBytes(name.endsWith(".phar") ? MAX_STUB_BYTES : 64);
			}
			if (isZip(head) || name.endsWith(".jar") || name.endsWith(".litemod") || name.endsWith(".zip")) {
				try (ZipFile zip = new ZipFile(path.toFile())) {
					identifyArchive(zip, name, kinds);
					return prepare(path, kinds, zip);
				}
			}
			if (name.endsWith(".phar") && isPhar(head)) kinds.add(Kind.POCKETMINE);
			if (name.endsWith(".dll") && isPeDll(path, head)) kinds.add(Kind.LEVILAMINA);
			if (miniWorldName(name)) kinds.add(Kind.MINIWORLD);
			return prepare(path, kinds, null);
		} catch (IOException | IllegalArgumentException e) {
			return new Package(path, List.copyOf(kinds), Status.UNREADABLE, List.of(), e.toString());
		}
	}

	private static String lowerName(Path path) {
		return path.getFileName().toString().toLowerCase(Locale.ROOT);
	}

	private static boolean miniWorldName(String name) {
		return name.endsWith(".mini") || name.endsWith(".mworld");
	}

	private static boolean isZip(byte[] head) {
		return head.length >= 4 && head[0] == 'P' && head[1] == 'K'
				&& ((head[2] == 3 && head[3] == 4) || (head[2] == 5 && head[3] == 6));
	}

	private static boolean isPhar(byte[] head) {
		String stub = new String(head, StandardCharsets.ISO_8859_1);
		int php = stub.indexOf("<?php");
		return php >= 0 && PHAR_HALT.matcher(stub).find(php + 5);
	}

	private static boolean isPeDll(Path path, byte[] head) throws IOException {
		if (head.length < 64 || head[0] != 'M' || head[1] != 'Z') return false;
		long offset = Integer.toUnsignedLong(ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getInt(0x3c));
		if (offset < 64) return false;
		try (FileChannel channel = FileChannel.open(path)) {
			if (offset > channel.size() - 24) return false;
			byte[] header = Channels.newInputStream(channel.position(offset)).readNBytes(24);
			if (header.length != 24) return false;
			ByteBuffer pe = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
			return pe.getInt(0) == 0x00004550 && (pe.getShort(22) & 0x2000) != 0;
		}
	}

	private static void identifyArchive(ZipFile zip, String name, Set<Kind> kinds) {
		if (name.endsWith(".phar")) {
			if (has(zip, "plugin.yml") || has(zip, ".phar/stub.php")) kinds.add(Kind.POCKETMINE);
			return;
		}
		if (has(zip, ForbricModDiscoverer.FABRIC_MANIFEST)) kinds.add(Kind.FABRIC);
		if (has(zip, ForbricModDiscoverer.NEOFORGE_MANIFEST)) kinds.add(Kind.NEOFORGE);
		if (has(zip, ForbricModDiscoverer.FORGE_MANIFEST)) kinds.add(Kind.FORGE);
		if (has(zip, "quilt.mod.json")) kinds.add(Kind.QUILT);
		if (has(zip, "litemod.json") || name.endsWith(".litemod")) kinds.add(Kind.LITELOADER);
		if (has(zip, "mcmod.info") && !kinds.contains(Kind.LITELOADER)) kinds.add(Kind.FORGE);
		if (has(zip, "riftmod.json")) kinds.add(Kind.RIFT);
		if (has(zip, "plugin.yml") || has(zip, "paper-plugin.yml")) kinds.add(Kind.BUKKIT);
		if (has(zip, "miniworld.addon.json") || miniWorldName(name)) kinds.add(Kind.MINIWORLD);
	}

	private static boolean has(ZipFile zip, String name) {
		var entry = zip.getEntry(name);
		return entry != null && !entry.isDirectory();
	}

	private static Package prepare(Path path, Set<Kind> kinds, ZipFile zip) throws IOException {
		List<Kind> detected = List.copyOf(kinds);
		if (detected.isEmpty()) {
			return new Package(path, detected, Status.UNKNOWN, List.of(), "no known format marker");
		}
		if (path.getFileName().toString().endsWith(".jar") && (kinds.contains(Kind.FABRIC) || kinds.contains(Kind.NEOFORGE))
				&& !(kinds.contains(Kind.FORGE) && MultiLoaderArbiter.refused(path))) {
			return new Package(path, detected, Status.NATIVE_CANDIDATE, List.of(), "use native discovery");
		}
		Path sidecar = path.resolveSibling(path.getFileName() + WORLD_SUFFIX);
		List<String> commands;
		if (Files.isRegularFile(sidecar)) {
			try (InputStream input = Files.newInputStream(sidecar)) {
				commands = readCommands(input);
			}
		} else if (zip != null && has(zip, WORLD_MANIFEST)) {
			try (InputStream input = zip.getInputStream(zip.getEntry(WORLD_MANIFEST))) {
				commands = readCommands(input);
			}
		} else {
			return new Package(path, detected, Status.ADAPTER_REQUIRED, List.of(), "no " + WORLD_MANIFEST);
		}
		return new Package(path, detected, Status.WORLD_BRIDGE, commands, commands.size() + " world-start command(s)");
	}

	private static List<String> readCommands(InputStream input) throws IOException {
		byte[] bytes = input.readNBytes(MAX_MANIFEST_BYTES + 1);
		if (bytes.length > MAX_MANIFEST_BYTES) throw new IOException(WORLD_MANIFEST + " exceeds " + MAX_MANIFEST_BYTES + " bytes");
		String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
		Config config;
		try {
			config = new JsonParser().setEmptyDataAccepted(false).setTrailingDataAccepted(false).parse(new StringReader(text));
		} catch (RuntimeException | StackOverflowError e) {
			throw new IOException("invalid " + WORLD_MANIFEST, e);
		}
		if (!Integer.valueOf(1).equals(config.get("schemaVersion"))) throw new IOException("schemaVersion must be 1");
		if (!(config.get("onWorldReady") instanceof List<?> values) || values.isEmpty() || values.size() > MAX_COMMANDS) {
			throw new IOException("onWorldReady must contain 1 to " + MAX_COMMANDS + " commands");
		}
		List<String> commands = new ArrayList<>();
		for (Object value : values) {
			if (!(value instanceof String command) || command.isBlank() || command.length() > MAX_COMMAND_LENGTH
					|| command.chars().anyMatch(Character::isISOControl)) {
				throw new IOException("onWorldReady entries must be non-empty single-line commands of at most "
						+ MAX_COMMAND_LENGTH + " characters");
			}
			commands.add(command.strip());
		}
		return commands;
	}
}
