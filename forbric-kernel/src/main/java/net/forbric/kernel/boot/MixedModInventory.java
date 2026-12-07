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
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import net.forbric.api.DiscoveredMod;
import net.forbric.api.ModCatalog;
import net.forbric.api.ModPresence;
import net.forbric.kernel.boot.MiniWorldBridge.Format;
import net.forbric.kernel.boot.WorldBridgeManifest.Hook;
import net.forbric.kernel.discovery.ForbricModDiscoverer;
import net.forbric.kernel.util.Caught;
import net.forbric.kernel.util.ForbricLog;

/** Inspects the instance's shared mods directory and prepares declarative world actions. */
public final class MixedModInventory {
	static final String WORLD_MANIFEST = "forbric-world.json";
	private static final String WORLD_SUFFIX = "." + WORLD_MANIFEST;
	private static final int MAX_STUB_BYTES = 64 * 1024;
	private static final Pattern PHAR_HALT = Pattern.compile("\\b__HALT_COMPILER\\s*\\(\\s*\\)\\s*;", Pattern.CASE_INSENSITIVE);
	private static final MixedModInventory EMPTY = new MixedModInventory(null, List.of());
	private static volatile MixedModInventory active = EMPTY;

	public enum Kind {
		FABRIC, NEOFORGE, FORGE, QUILT, LITELOADER, RIFT, BUKKIT, POCKETMINE, LEVILAMINA, MINIWORLD, MINIWORLD_PLUGIN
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

	private record Entry(Package info, WorldBridgeManifest manifest) { }

	private final List<Package> packages;
	private final List<MixedModSession.Binding> bridges;
	private final Set<Path> bridgedPaths;
	private final Path reportPath;
	private volatile List<MixedModReport.Row> reportRows;

	private MixedModInventory(Path modsDir, List<Entry> entries) {
		packages = entries.stream().map(Entry::info).toList();
		bridges = entries.stream().filter(entry -> entry.manifest() != null)
				.map(entry -> new MixedModSession.Binding(entry.info().path(), entry.manifest())).toList();
		var paths = new LinkedHashSet<Path>();
		for (var bridge : bridges) paths.add(key(bridge.path()));
		bridgedPaths = Set.copyOf(paths);
		Path instance = modsDir == null ? null : key(modsDir).getParent();
		reportPath = instance == null ? null : instance.resolve(".forbric-kernel").resolve("mixed-mods.json");
		reportRows = MixedModReport.snapshot(this, null);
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
			Caught.warn(e, "[Forbric/MixedMods] Could not inventory %s; continuing with native discovery", modsDir);
			inventory = new MixedModInventory(modsDir, List.of());
		}
		active = inventory;
		inventory.writeReport(null);
		for (Package entry : inventory.packages()) {
			if (entry.status() == Status.NATIVE_CANDIDATE) continue;
			ForbricLog.info("[Forbric/MixedMods] %s %s: %s (%s)", entry.path().getFileName(), entry.kinds(),
					entry.status(), entry.detail());
		}
		return inventory;
	}

	boolean isBridged(Path path) {
		return bridgedPaths.contains(key(path));
	}

	private static Path key(Path path) {
		return path.toAbsolutePath().normalize();
	}

	static MixedModInventory scan(Path modsDir, Predicate<Path> disabled) throws IOException {
		if (!Files.isDirectory(modsDir)) return new MixedModInventory(modsDir, List.of());
		try (var files = Files.list(modsDir)) {
			return new MixedModInventory(modsDir, files.filter(Files::isRegularFile)
					.filter(path -> !isBridgeDescriptor(lowerName(path))).sorted()
					.map(path -> inspect(path, disabled.test(path))).toList());
		} catch (UncheckedIOException e) {
			throw e.getCause();
		}
	}

	public List<Activation> activateWorld(Consumer<String> execute) {
		return openWorld().start(execute);
	}

	public MixedModSession openWorld() {
		return openWorldWithBuiltins(Set.of());
	}

	public MixedModSession openWorldWithBuiltins(Set<String> builtins) {
		var platformIds = new LinkedHashSet<>(builtins);
		var fabricKnown = KernelFabricEcosystem.knownModIds();
		for (String id : List.of("minecraft", "java", "fabricloader")) {
			if (fabricKnown.contains(id)) platformIds.add("fabric:" + id);
		}
		return openWorld(nativeDependencies(platformIds, ModCatalog.everything(), ModPresence::metadata));
	}

	static Set<String> nativeDependencies(Set<String> builtins, List<ModCatalog.Entry> mods,
			Function<String, DiscoveredMod> metadata) {
		Set<String> nativeMods = new LinkedHashSet<>(builtins);
		for (ModCatalog.Entry mod : mods) {
			if (mod.ecosystem() == null || (mod.status() != ModCatalog.Status.OK && mod.status() != ModCatalog.Status.DEGRADED)) continue;
			String prefix = mod.ecosystem().name().toLowerCase(Locale.ROOT) + ":";
			nativeMods.add(prefix + mod.modId());
			DiscoveredMod declared = metadata.apply(mod.modId());
			if (declared == null || declared.getEcosystem() != mod.ecosystem() || !mod.modId().equals(declared.getId())) continue;
			for (String alias : declared.getAliases()) {
				if (alias != null && !alias.isBlank()) nativeMods.add(prefix + alias);
			}
		}
		return Set.copyOf(nativeMods);
	}

	public MixedModSession openWorld(Set<String> nativeMods) {
		return new MixedModSession(bridges, nativeMods);
	}

	public boolean hasBridges() {
		return !bridges.isEmpty();
	}

	public Path reportPath() {
		return reportPath;
	}

	public List<MixedModReport.Row> reportRows() {
		return reportRows;
	}

	public void publishReport(MixedModSession world) {
		reportRows = MixedModReport.snapshot(this, world);
	}

	public void writeReport(MixedModSession world) {
		publishReport(world);
		if (reportPath == null) return;
		try {
			MixedModReport.write(reportPath, reportRows);
		} catch (IOException e) {
			Caught.warn(e, "[Forbric/MixedMods] Could not write %s; keeping in-memory inventory", reportPath);
		}
	}

	private static Entry finding(Path path, List<Kind> kinds, Status status, String detail) {
		return new Entry(new Package(path, kinds, status, List.of(), detail), null);
	}

	private static Entry inspect(Path path, boolean disabled) {
		String name = lowerName(path);
		if (disabled || name.endsWith(".disabled")) {
			return finding(path, List.of(), Status.DISABLED, "switched off by file name");
		}
		Set<Kind> kinds = new LinkedHashSet<>();
		if (name.endsWith(".mini") || name.endsWith(".mworld")) kinds.add(Kind.MINIWORLD);
		if (name.endsWith(".mplugin")) kinds.add(Kind.MINIWORLD_PLUGIN);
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
			return prepare(path, kinds, null);
		} catch (IOException | IllegalArgumentException e) {
			Caught.expected(e);
			return finding(path, List.copyOf(kinds), Status.UNREADABLE, e.toString());
		}
	}

	private static String lowerName(Path path) {
		return path.getFileName().toString().toLowerCase(Locale.ROOT);
	}

	private static boolean isBridgeDescriptor(String name) {
		if (name.equals(WORLD_MANIFEST) || name.endsWith(WORLD_SUFFIX)) return true;
		for (Format format : Format.values()) {
			if (name.equals(format.descriptor) || name.endsWith(format.suffix)) return true;
		}
		return false;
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
	}

	private static boolean has(ZipFile zip, String name) {
		var entry = zip.getEntry(name);
		return entry != null && !entry.isDirectory();
	}

	private static Entry prepare(Path path, Set<Kind> kinds, ZipFile zip) throws IOException {
		Path addonSidecar = path.resolveSibling(path.getFileName() + Format.ADDON.suffix);
		Path pluginSidecar = path.resolveSibling(path.getFileName() + Format.PLUGIN.suffix);
		boolean sideAddon = Files.isRegularFile(addonSidecar);
		boolean sidePlugin = Files.isRegularFile(pluginSidecar);
		boolean zipAddon = zip != null && has(zip, Format.ADDON.descriptor);
		boolean zipPlugin = zip != null && has(zip, Format.PLUGIN.descriptor);
		if (sideAddon || zipAddon) kinds.add(Kind.MINIWORLD);
		if (sidePlugin || zipPlugin) kinds.add(Kind.MINIWORLD_PLUGIN);
		List<Kind> detected = List.copyOf(kinds);
		if (detected.isEmpty()) {
			return finding(path, detected, Status.UNKNOWN, "no known format marker");
		}
		if (path.getFileName().toString().endsWith(".jar") && (kinds.contains(Kind.FABRIC) || kinds.contains(Kind.NEOFORGE))
				&& !(kinds.contains(Kind.FORGE) && MultiLoaderArbiter.refused(path))) {
			return finding(path, detected, Status.NATIVE_CANDIDATE, "use native discovery");
		}
		Path sidecar = path.resolveSibling(path.getFileName() + WORLD_SUFFIX);
		WorldBridgeManifest manifest;
		boolean miniWorld = false;
		if (Files.isRegularFile(sidecar)) {
			try (InputStream input = Files.newInputStream(sidecar)) {
				manifest = WorldBridgeManifest.read(input, zip);
			}
		} else if (zip != null && has(zip, WORLD_MANIFEST)) {
			try (InputStream input = zip.getInputStream(zip.getEntry(WORLD_MANIFEST))) {
				manifest = WorldBridgeManifest.read(input, zip);
			}
		} else if (sideAddon || sidePlugin) {
			Format format = miniWorldFormat(sideAddon, sidePlugin);
			try (InputStream input = Files.newInputStream(format == Format.ADDON ? addonSidecar : pluginSidecar)) {
				manifest = MiniWorldBridge.read(input, zip, format);
			}
			miniWorld = true;
		} else if (zip != null && (zipAddon || zipPlugin)) {
			Format format = miniWorldFormat(zipAddon, zipPlugin);
			try (InputStream input = zip.getInputStream(zip.getEntry(format.descriptor))) {
				manifest = MiniWorldBridge.read(input, zip, format);
			}
			miniWorld = true;
		} else {
			String expected = kinds.contains(Kind.MINIWORLD_PLUGIN) ? Format.PLUGIN.descriptor
					: kinds.contains(Kind.MINIWORLD) ? Format.ADDON.descriptor : WORLD_MANIFEST;
			return finding(path, detected, Status.ADAPTER_REQUIRED, "no " + expected);
		}
		String detail = manifest.id().isEmpty() ? "world-start commands"
				: (miniWorld ? "Mini World bridge " : "bridge ") + manifest.id();
		return new Entry(new Package(path, detected, Status.WORLD_BRIDGE, manifest.commands(Hook.START), detail), manifest);
	}

	private static Format miniWorldFormat(boolean addon, boolean plugin) throws IOException {
		if (addon && plugin) throw new IOException("ambiguous Mini World descriptors: add-on and plugin pack at the same priority");
		return addon ? Format.ADDON : Format.PLUGIN;
	}
}
