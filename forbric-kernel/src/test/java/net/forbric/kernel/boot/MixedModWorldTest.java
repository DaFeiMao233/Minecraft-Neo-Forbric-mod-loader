package net.forbric.kernel.boot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.forbric.api.DiscoveredMod;
import net.forbric.api.Ecosystem;
import net.forbric.api.ModCatalog;

class MixedModWorldTest {
	@TempDir Path mods;

	@Test
	void foreignPacksShareLifecycleAndUseReverseOrderDuringShutdown() throws IOException {
		archive("a-bukkit.jar", "plugin.yml", """
				{"schemaVersion":2,"id":"town","requires":["rooms","fabric:example"],
				 "onWorldReady":["say town loaded"],"onWorldStop":["say town stopped"],
				 "onPlayerJoin":["tag @s add welcomed"],"onPlayerLeave":["say logout"]}
				""", Map.of());
		archive("z-quilt.jar", "quilt.mod.json", """
				{"schemaVersion":2,"id":"rooms","onWorldReady":["say rooms loaded"],
				 "onWorldStop":["say rooms stopped"],"onTick":{"every":2,"commands":["say rooms tick"]}}
				""", Map.of());
		var world = MixedModInventory.scan(mods, path -> false).openWorld(Set.of("fabric:example"));
		UUID player = new UUID(0, 1);
		List<String> commands = new ArrayList<>();
		world.start(commands::add);
		world.start(commands::add);
		world.playerJoined(player, commands::add);
		world.tick(commands::add);
		world.tick(commands::add);
		world.playerLeft(player, commands::add);
		world.stop(commands::add, id -> commands::add);
		world.tick(commands::add);
		world.stop(commands::add, id -> commands::add);

		assertEquals(List.of("say rooms loaded", "say town loaded", "tag @s add welcomed", "say rooms tick",
				"say logout", "say town stopped", "say rooms stopped"), commands);
	}

	@Test
	void shutdownDispatchesExactlyOneLeaveForEachRemainingPlayerBeforeWorldStop() throws IOException {
		archive("rooms.jar", "plugin.yml", """
				{"schemaVersion":2,"id":"rooms","onPlayerJoin":["join"],"onPlayerLeave":["leave"],"onWorldStop":["stop"]}
				""", Map.of());
		var world = MixedModInventory.scan(mods, path -> false).openWorld(Set.of());
		UUID first = new UUID(0, 1);
		UUID second = new UUID(0, 2);
		UUID third = new UUID(0, 3);
		List<String> commands = new ArrayList<>();
		world.start(commands::add);
		world.playerJoined(first, command -> commands.add(command + " first"));
		world.playerJoined(second, command -> commands.add(command + " second"));
		world.playerJoined(second, command -> commands.add(command + " second duplicate"));
		world.playerJoined(third, command -> commands.add(command + " third"));
		world.playerLeft(first, command -> commands.add(command + " first"));
		world.stop(commands::add, player -> command -> commands.add(command + (player.equals(second) ? " second" : " third")));
		world.playerLeft(second, command -> commands.add(command + " second duplicate"));

		assertEquals(List.of("join first", "join second", "join third", "leave first", "leave second", "leave third", "stop"),
				commands);
	}

	@Test
	void nativeRequirementsIncludeInstalledAliasesAndVerifiedBuiltins() throws IOException {
		pack("ready.jar", "ready", "[\"fabric:library_alias\",\"neoforge:neoforge\"]", "[]");
		pack("wrong-ecosystem.jar", "wrong_ecosystem", "[\"neoforge:library_alias\"]", "[]");
		pack("failed.jar", "failed", "[\"fabric:failed_alias\"]", "[]");
		var library = new DiscoveredMod(Ecosystem.FABRIC, "library", "1", "Library", List.of(), List.of(), "", "library.jar")
				.withAliases(List.of("library_alias"));
		var failed = new DiscoveredMod(Ecosystem.FABRIC, "broken", "1", "Broken", List.of(), List.of(), "", "broken.jar")
				.withAliases(List.of("failed_alias"));
		var available = MixedModInventory.nativeDependencies(Set.of("neoforge:neoforge"), List.of(
				new ModCatalog.Entry(Ecosystem.FABRIC, "library", "Library", "1", "", List.of(), "library.jar", "", "")
						.withStatus(ModCatalog.Status.DEGRADED, "optional integration unavailable"),
				new ModCatalog.Entry(Ecosystem.FABRIC, "broken", "Broken", "1", "", List.of(), "broken.jar", "", "")
						.withStatus(ModCatalog.Status.FAILED, "constructor failure")),
				Map.of("library", library, "broken", failed)::get);
		var world = MixedModInventory.scan(mods, path -> false).openWorld(available);
		List<String> commands = new ArrayList<>();
		world.start(commands::add);

		assertEquals(Set.of("neoforge:neoforge", "fabric:library", "fabric:library_alias"), available);
		assertEquals(List.of("say ready"), commands);
	}

	@Test
	void packageFunctionsExpandInPlaceAndKeepExecutionGoingAfterFailure() throws IOException {
		archive("spawns.phar", "plugin.yml", """
				{"schemaVersion":2,"id":"spawns","onWorldReady":["say before",{"function":"hooks/setup.mcfunction"},"say after"]}
				""", Map.of("hooks/setup.mcfunction", "# setup\n\nsay loaded\nunknown\nsay recovered\n"));
		var world = MixedModInventory.scan(mods, path -> false).openWorld(Set.of());
		List<String> commands = new ArrayList<>();
		var results = world.start(command -> {
			if (command.equals("unknown")) throw new IllegalArgumentException("unregistered command");
			commands.add(command);
		});

		assertEquals(List.of("say before", "say loaded", "say recovered", "say after"), commands);
		assertEquals(4, results.getFirst().applied());
		assertEquals(3, results.getFirst().failures().getFirst().commandIndex());
		assertEquals(1, world.snapshot().getFirst().failed());
	}

	@Test
	void blockedDependenciesAndDuplicateIdsDoNotStopIndependentPacks() throws IOException {
		pack("01.jar", "alpha", "[\"beta\"]", "[]");
		pack("02.jar", "beta", "[\"alpha\"]", "[]");
		pack("03.jar", "indirect", "[\"missing_native\"]", "[]");
		pack("04.jar", "missing_native", "[\"neoforge:weather\"]", "[]");
		pack("05.jar", "used_twice", "[]", "[]");
		pack("06.jar", "used_twice", "[]", "[]");
		pack("07.jar", "depends_on_duplicate", "[\"used_twice\"]", "[]");
		pack("08.jar", "independent", "[]", "[\"alpha\",\"not_present\"]");
		var world = MixedModInventory.scan(mods, path -> false).openWorld(Set.of("fabric:weather"));
		List<String> commands = new ArrayList<>();
		world.start(commands::add);

		assertEquals(List.of("say independent"), commands);
		assertEquals(7, world.snapshot().stream().filter(row -> !row.blockedBy().isEmpty()).count());
		assertTrue(world.snapshot().stream().anyMatch(row -> row.id().equals("missing_native")
				&& row.blockedBy().contains("neoforge:weather")));
	}

	@Test
	void softOrderingNeverBlocksAModEvenWhenPreferencesConflict() throws IOException {
		pack("a.jar", "a", "[]", "[\"c\"]");
		pack("b.jar", "b", "[\"a\"]", "[]");
		pack("c.jar", "c", "[]", "[\"b\"]");
		List<String> commands = new ArrayList<>();
		MixedModInventory.scan(mods, path -> false).openWorld(Set.of()).start(commands::add);
		assertEquals(List.of("say c", "say a", "say b"), commands);
	}

	@Test
	void worldTickDefersWholeBatchesAndDoesNotStarveDeferredPacks() throws IOException {
		for (int i = 0; i < 6; i++) {
			String id = "pack" + i;
			tickPack(id + ".jar", id, "[]", 1, 64);
		}
		var world = MixedModInventory.scan(mods, path -> false).openWorld(Set.of());
		List<String> commands = new ArrayList<>();
		world.start(commands::add);
		world.tick(commands::add);
		assertEquals(256, commands.size());
		assertFalse(commands.contains("say pack4"));
		commands.clear();
		world.tick(commands::add);
		assertEquals(256, commands.size());
		assertEquals("say pack4", commands.getFirst());
		assertEquals("say pack5", commands.get(64));
	}

	@Test
	void deferredTickWaitsForDuePrerequisitesAndRunsAfterTheyGetTime() throws IOException {
		for (int i = 0; i < 4; i++) tickPack("a" + i + ".jar", "filler" + i, "[]", 1, 64);
		tickPack("dependent.jar", "dependent", "[\"middle\",\"upstream1\",\"upstream2\",\"upstream3\"]", 1, 1);
		pack("middle.jar", "middle", "[\"upstream3\",\"upstream0\"]", "[]");
		for (int i = 0; i < 4; i++) {
			tickPack("z" + i + ".jar", "upstream" + i, "[]", i == 3 ? 2 : 1, 64);
		}
		var world = MixedModInventory.scan(mods, path -> false).openWorld(Set.of());
		List<String> commands = new ArrayList<>();
		world.start(command -> {});
		world.tick(commands::add);
		assertEquals(256, commands.size());
		assertTrue(commands.stream().allMatch(command -> command.startsWith("say filler")));

		commands.clear();
		world.tick(commands::add);
		assertEquals(256, commands.size());
		assertEquals(Set.of("say upstream0", "say upstream1", "say upstream2", "say upstream3"), Set.copyOf(commands));

		commands.clear();
		world.tick(commands::add);
		assertEquals("say dependent", commands.getFirst());
	}

	@Test
	void blockedWorldStateIsReportedAlongsideDiscoveryWithStableOrder() throws IOException {
		mods = Files.createDirectory(mods.resolve("mods"));
		pack("a.jar", "a", "[\"fabric:missing\"]", "[]");
		pack("b.jar", "b", "[]", "[]");
		Path ordinary = mods.resolve("c.txt");
		Files.writeString(ordinary, "test");
		var inventory = MixedModInventory.scan(mods, path -> false);
		assertEquals("WORLD_BRIDGE", inventory.reportRows().getFirst().status());
		var world = inventory.openWorld(Set.of());
		world.start(command -> {});
		inventory.writeReport(world);
		var report = inventory.reportRows();
		assertEquals(List.of("a.jar", "b.jar", "c.txt"), report.stream().map(MixedModReport.Row::fileName).toList());
		assertEquals(List.of("BLOCKED", "ACTIVE", "UNKNOWN"), report.stream().map(MixedModReport.Row::status).toList());
		assertEquals(1, report.get(1).applied());
		assertTrue(Files.readString(inventory.reportPath()).contains("\"status\":\"ACTIVE\""));
	}

	@Test
	void invalidTickOrArchiveFunctionReferencesStayOutOfTheWorld() throws IOException {
		archive("unsafe.jar", "plugin.yml", """
				{"schemaVersion":2,"id":"unsafe","onWorldReady":[{"function":"../escape.mcfunction"}]}
				""", Map.of("../escape.mcfunction", "say escape"));
		archive("invalid.jar", "plugin.yml", """
				{"schemaVersion":2,"id":"invalid","onTick":{"every":0,"commands":["say tick"]}}
				""", Map.of());
		var inventory = MixedModInventory.scan(mods, path -> false);
		assertEquals(List.of(MixedModInventory.Status.UNREADABLE, MixedModInventory.Status.UNREADABLE),
				inventory.packages().stream().map(MixedModInventory.Package::status).toList());
	}

	private void tickPack(String file, String id, String requires, int every, int size) throws IOException {
		String commands = String.join(",", java.util.Collections.nCopies(size, "\"say " + id + "\""));
		archive(file, "plugin.yml", """
				{"schemaVersion":2,"id":"%s","requires":%s,"onTick":{"every":%d,"commands":[%s]}}
				""".formatted(id, requires, every, commands), Map.of());
	}

	private void pack(String file, String id, String requires, String after) throws IOException {
		archive(file, "plugin.yml", """
				{"schemaVersion":2,"id":"%s","requires":%s,"loadAfter":%s,"onWorldReady":["say %s"]}
				""".formatted(id, requires, after, id), Map.of());
	}

	private void archive(String file, String typeMarker, String manifest, Map<String, String> resources) throws IOException {
		try (var output = new ZipOutputStream(Files.newOutputStream(mods.resolve(file)))) {
			entry(output, typeMarker, "{}");
			entry(output, "forbric-world.json", manifest);
			for (var resource : resources.entrySet()) entry(output, resource.getKey(), resource.getValue());
		}
	}

	private static void entry(ZipOutputStream output, String name, String text) throws IOException {
		output.putNextEntry(new ZipEntry(name));
		output.write(text.getBytes(StandardCharsets.UTF_8));
		output.closeEntry();
	}
}
