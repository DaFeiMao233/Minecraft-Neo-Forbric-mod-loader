/*
 * Copyright 2026 The Forbric Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package net.forbric.kernel.boot;

import static net.forbric.kernel.boot.MixedModInventory.Kind.*;
import static net.forbric.kernel.boot.MixedModInventory.Status.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MixedModInventoryTest {
	@TempDir Path mods;

	@Test
	void recognizesPackagesByTheirContentsInOneDirectory() throws IOException {
		archive("z-jvm.jar", Map.of("fabric.mod.json", "{}", "META-INF/neoforge.mods.toml", ""));
		archive("forge.jar", Map.of("META-INF/mods.toml", ""));
		archive("quilt.jar", Map.of("quilt.mod.json", "{}"));
		archive("legacy.litemod", Map.of("litemod.json", "{}"));
		archive("rift.jar", Map.of("riftmod.json", "{}"));
		archive("plugin.jar", Map.of("paper-plugin.yml", "name: Rooms"));
		archive("php.phar", Map.of("plugin.yml", "name: Rooms"));
		writePhar("native.phar");
		writeDll("native.dll");
		archive("addon.zip", Map.of("miniworld.addon.json", "{}"));
		Files.write(mods.resolve("map.mworld"), new byte[] {1, 2, 3});
		archive("library.jar", Map.of("settings.json", "{}"));
		Files.createDirectory(mods.resolve("folder.jar"));

		var inventory = scan();
		var files = byName(inventory);
		assertEquals(List.of("addon.zip", "forge.jar", "legacy.litemod", "library.jar", "map.mworld", "native.dll",
				"native.phar", "php.phar", "plugin.jar", "quilt.jar", "rift.jar", "z-jvm.jar"),
				inventory.packages().stream().map(entry -> entry.path().getFileName().toString()).toList());
		assertEquals(List.of(FABRIC, NEOFORGE), files.get("z-jvm.jar").kinds());
		assertEquals(NATIVE_CANDIDATE, files.get("z-jvm.jar").status());
		assertEquals(List.of(FORGE), files.get("forge.jar").kinds());
		assertEquals(ADAPTER_REQUIRED, files.get("forge.jar").status());
		assertEquals(List.of(QUILT), files.get("quilt.jar").kinds());
		assertEquals(List.of(LITELOADER), files.get("legacy.litemod").kinds());
		assertEquals(List.of(RIFT), files.get("rift.jar").kinds());
		assertEquals(List.of(BUKKIT), files.get("plugin.jar").kinds());
		assertEquals(List.of(POCKETMINE), files.get("php.phar").kinds());
		assertEquals(List.of(POCKETMINE), files.get("native.phar").kinds());
		assertEquals(List.of(LEVILAMINA), files.get("native.dll").kinds());
		assertEquals(List.of(MINIWORLD), files.get("addon.zip").kinds());
		assertEquals(List.of(MINIWORLD), files.get("map.mworld").kinds());
		assertEquals(UNKNOWN, files.get("library.jar").status());
	}

	@Test
	void isolatesDamagedPackagesAndDoesNotTrustExecutableSuffixes() throws IOException {
		Files.write(mods.resolve("a-bad.jar"), new byte[] {'P', 'K', 3, 4});
		Files.writeString(mods.resolve("a-fake.phar"), "<?php echo 'hi'; ?>");
		Files.write(mods.resolve("a-fake.dll"), new byte[] {'M', 'Z', 0, 0});
		archive("z-good.jar", Map.of("fabric.mod.json", "{}"));

		var files = byName(scan());
		assertEquals(UNREADABLE, files.get("a-bad.jar").status());
		assertEquals(UNKNOWN, files.get("a-fake.phar").status());
		assertEquals(UNKNOWN, files.get("a-fake.dll").status());
		assertEquals(NATIVE_CANDIDATE, files.get("z-good.jar").status());
	}

	@Test
	void runsPackagedAndAdjacentWorldActionsTogetherAndIsolatesFailedCommands() throws IOException {
		archive("bukkit.jar", Map.of("plugin.yml", "name: Spawn", "forbric-world.json",
				"{\"schemaVersion\":1,\"onWorldReady\":[\"say bukkit\",\"unknown_command\",\"say recovered\"]}"));
		writeDll("native.dll");
		Files.writeString(mods.resolve("native.dll.forbric-world.json"),
				"{\"schemaVersion\":1,\"onWorldReady\":[\"say native\"]}");
		archive("unadapted.jar", Map.of("litemod.json", "{}"));

		var inventory = scan();
		assertEquals(3, inventory.packages().size());
		assertEquals(WORLD_BRIDGE, byName(inventory).get("native.dll").status());
		var commands = new ArrayList<String>();
		var activations = inventory.activateWorld(command -> {
			if (command.equals("unknown_command")) throw new IllegalArgumentException("invalid command");
			commands.add(command);
		});

		assertEquals(List.of("say bukkit", "say recovered", "say native"), commands);
		assertEquals(List.of(2, 1), activations.stream().map(MixedModInventory.Activation::applied).toList());
		assertEquals(List.of(1, 0), activations.stream().map(result -> result.failures().size()).toList());
	}

	@Test
	void refusesMalformedDeclarationsAndHonorsDisabledFilenames() throws IOException {
		String valid = "{\"schemaVersion\":1,\"onWorldReady\":[\"say loaded\"]}";
		archive("disabled.jar", Map.of("riftmod.json", "{}", "forbric-world.json", valid));
		archive("suffix.litemod.disabled", Map.of("litemod.json", "{}", "forbric-world.json", valid));
		archive("invalid.jar", Map.of("quilt.mod.json", "{}", "forbric-world.json",
				"{\"schemaVersion\":1,\"onWorldReady\":[\"say first\",42]}"));
		archive("unknown.jar", Map.of("forbric-world.json", valid));

		var inventory = MixedModInventory.scan(mods, path -> path.getFileName().toString().equals("disabled.jar"));
		var files = byName(inventory);
		assertEquals(DISABLED, files.get("disabled.jar").status());
		assertEquals(DISABLED, files.get("suffix.litemod.disabled").status());
		assertEquals(UNREADABLE, files.get("invalid.jar").status());
		assertEquals(List.of(QUILT), files.get("invalid.jar").kinds());
		assertEquals(UNKNOWN, files.get("unknown.jar").status());
		var commands = new ArrayList<String>();
		inventory.activateWorld(commands::add);
		assertEquals(List.of(), commands);
	}

	private MixedModInventory scan() throws IOException {
		return MixedModInventory.scan(mods, path -> false);
	}

	private static Map<String, MixedModInventory.Package> byName(MixedModInventory inventory) {
		return inventory.packages().stream().collect(Collectors.toMap(entry -> entry.path().getFileName().toString(),
				Function.identity()));
	}

	private void archive(String name, Map<String, String> entries) throws IOException {
		try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(mods.resolve(name)))) {
			for (var entry : entries.entrySet()) {
				out.putNextEntry(new ZipEntry(entry.getKey()));
				out.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
				out.closeEntry();
			}
		}
	}

	private void writeDll(String name) throws IOException {
		ByteBuffer bytes = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN);
		bytes.putShort(0, (short) 0x5a4d);
		bytes.putInt(0x3c, 0x40);
		bytes.putInt(0x40, 0x4550);
		bytes.putShort(0x40 + 22, (short) 0x2000);
		Files.write(mods.resolve(name), bytes.array());
	}

	private void writePhar(String name) throws IOException {
		Files.writeString(mods.resolve(name), "<?php __HALT_COMPILER(); ?>\r\n");
	}
}
