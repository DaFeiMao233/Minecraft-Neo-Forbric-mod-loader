package net.forbric.kernel.boot;

import static net.forbric.kernel.boot.MixedModInventory.Status.ADAPTER_REQUIRED;
import static net.forbric.kernel.boot.MixedModInventory.Status.DISABLED;
import static net.forbric.kernel.boot.MixedModInventory.Status.NATIVE_CANDIDATE;
import static net.forbric.kernel.boot.MixedModInventory.Status.UNREADABLE;
import static net.forbric.kernel.boot.MixedModInventory.Status.WORLD_BRIDGE;
import static org.junit.jupiter.api.Assertions.assertEquals;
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

class MiniWorldBridgeTest {
	@TempDir Path instance;

	@Test
	void loadsAnAddonAndAPluginPackInDependencyOrderInTheSameWorld() throws IOException {
		archive("z-garden.zip", Map.of("miniworld.addon.json", """
				{"schemaVersion":1,"id":"garden","mappings":{"blocks":{"101":"minecraft:oak_planks"},
				  "entities":{"helper":"minecraft:villager"},"structures":{"hut":"village:hut"},
				  "dimensions":{"surface":"minecraft:overworld"}},"events":{"Game.Start":[
				  {"action":"setBlock","block":101,"at":[8,64,10],"dimension":"surface"},
				  {"action":"spawnEntity","entity":"helper","at":[9,65,10]},
				  {"action":"loadStructure","structure":"hut","at":[10,64,10]}]}}
				"""));
		archive("a-visitors.mplugin", Map.of("miniworld.plugin.json", """
				{"schemaVersion":1,"id":"visitors","requires":["garden","fabric:base"],
				 "events":{"Game.End":[{"action":"broadcast","text":"closed"}]},
				 "mappings":{"items":{"food":"minecraft:bread"}},"plugins":[
				  {"id":"welcome","events":{"Game.Start":[{"action":"broadcast","text":"garden ready"}],
				   "Game.AnyPlayer.EnterGame":[{"action":"giveItem","item":"food","count":3},
				   {"action":"message","text":"Welcome, \\"visitor\\""}],
				   "Game.AnyPlayer.LeaveGame":[{"action":"removeTag","tag":"visitor"}],
				   "Game.End":[{"action":"broadcast","text":"welcome stopped"}]}},
				  {"id":"tour","mappings":{"items":{"food":"minecraft:apple"}},"events":{
				   "Player.EnterGame":[{"action":"giveItem","item":"food"}],
				   "Game.End":[{"action":"broadcast","text":"tour stopped"}]}}]}
				"""));

		var inventory = scan();
		assertEquals(List.of("MINIWORLD_PLUGIN", "MINIWORLD"), inventory.packages().stream()
				.map(pack -> pack.kinds().getFirst().name()).toList());
		assertTrue(inventory.packages().stream().allMatch(pack -> pack.status() == WORLD_BRIDGE));
		var world = inventory.openWorld(Set.of("fabric:base"));
		var commands = new ArrayList<String>();
		world.start(commands::add);
		UUID visitor = UUID.randomUUID();
		world.playerJoined(visitor, commands::add);
		world.playerLeft(visitor, commands::add);
		world.stop(commands::add, ignored -> null);
		assertEquals(List.of(
				"execute in minecraft:overworld run setblock 8 64 10 minecraft:oak_planks",
				"summon minecraft:villager 9 65 10", "place template village:hut 10 64 10",
				"tellraw @a {\"text\":\"garden ready\"}", "give @s minecraft:bread 3",
				"tellraw @s {\"text\":\"Welcome, \\\"visitor\\\"\"}", "give @s minecraft:apple 1", "tag @s remove visitor",
				"tellraw @a {\"text\":\"tour stopped\"}", "tellraw @a {\"text\":\"welcome stopped\"}",
				"tellraw @a {\"text\":\"closed\"}"), commands);
		inventory.publishReport(world);
		assertEquals("visitors", inventory.reportRows().getFirst().bridgeId());
		assertEquals("STOPPED", inventory.reportRows().getFirst().status());

		var missing = inventory.openWorld(Set.of());
		commands.clear();
		missing.start(commands::add);
		assertEquals(3, commands.size());
		assertTrue(missing.snapshot().getFirst().blockedBy().contains("fabric:base"));
	}

	@Test
	void mapsTheTypedActionsAndKeepsPeriodicBatchesOnTheirDeclaredCadence() throws IOException {
		archive("controls.mini", Map.of("miniworld.addon.json", """
				{"schemaVersion":1,"id":"controls","mappings":{
				 "blocks":{"tile":"minecraft:oak_log[axis=y]"}, "items":{"food":"minecraft:bread"},
				 "effects":{"fast":"minecraft:speed"}, "recipes":{"lamp":"minecraft:torch"},
				 "sounds":{"bell":"minecraft:block.bell.use"}, "particles":{"spark":"minecraft:end_rod"}},
				 "events":{"Game.Start":[
				   {"action":"fillBlocks","block":"tile","from":["~",0,"~1"],"to":["~2",0,"~3"]},
				   {"action":"removeBlock","at":[0,0,0]}, {"action":"setWeather","weather":"rain"},
				   {"action":"setTime","time":12000}, {"action":"createScore","objective":"mw_level"},
				   {"action":"function","path":"functions/setup.mcfunction"}],
				  "Player.EnterGame":[
				   {"action":"teleport","at":[10,65,-4]}, {"action":"clearItem","item":"food","count":2},
				   {"action":"applyEffect","effect":"fast","seconds":12,"amplifier":1},
				   {"action":"clearEffect","effect":"fast"}, {"action":"unlockRecipe","recipe":"lamp"},
				   {"action":"playSound","sound":"bell","target":"nearest"},
				   {"action":"particle","particle":"spark","at":["~","~1","~"],"count":4},
				   {"action":"title","text":"Hello"}, {"action":"addTag","tag":"ready"},
				   {"action":"setScore","objective":"mw_level","value":-2}],
				  "Game.RunTime":{"every":2,"actions":[{"action":"addScore","target":"all","objective":"mw_level","value":1}]},
				  "Game.End":[{"action":"removeScore","objective":"mw_level"}]}}
				""", "functions/setup.mcfunction", "# Setup\nsay loaded\n"));
		var commands = new ArrayList<String>();
		var world = scan().openWorld(Set.of());
		world.start(commands::add);
		world.playerJoined(UUID.randomUUID(), commands::add);
		assertEquals(List.of("fill ~ 0 ~1 ~2 0 ~3 minecraft:oak_log[axis=y]", "setblock 0 0 0 minecraft:air",
				"weather rain", "time set 12000", "scoreboard objectives add mw_level dummy", "say loaded",
				"tp @s 10 65 -4", "clear @s minecraft:bread 2", "effect give @s minecraft:speed 12 1",
				"effect clear @s minecraft:speed", "recipe give @s minecraft:torch",
				"playsound minecraft:block.bell.use master @p ~ ~ ~", "particle minecraft:end_rod ~ ~1 ~ 0 0 0 0 4 normal",
				"title @s title {\"text\":\"Hello\"}", "tag @s add ready", "scoreboard players set @s mw_level -2"), commands);
		commands.clear();
		world.tick(commands::add);
		assertEquals(List.of(), commands);
		world.tick(commands::add);
		world.stop(commands::add, ignored -> null);
		assertEquals(List.of("scoreboard players add @a mw_level 1", "scoreboard objectives remove mw_level"), commands);
	}

	@Test
	void routesRespawnAndBlockHooksThroughTheWorldSessionWithMappedConditions() throws IOException {
		archive("triggers.mworld", Map.of("miniworld.addon.json", """
				{"schemaVersion":1,"id":"triggers","mappings":{"blocks":{"trigger":"minecraft:oak_log[axis=y]"}},
				 "events":{"Player.Revive":[{"action":"message","text":"respawn"}],
				  "Block.PlaceBy":[{"action":"addTag","tag":"placed","ifBlock":"trigger"}],
				  "Block.DestroyBy":[{"action":"addTag","tag":"broken","ifBlock":"trigger"}],
				  "Player.ClickBlock":[{"action":"message","text":"clicked","ifBlock":"trigger","dimension":"minecraft:overworld"},
				   {"action":"function","path":"functions/click.mcfunction","ifBlock":"trigger"}]}}
				""", "functions/click.mcfunction", "say click\nsay done\n"));
		var commands = new ArrayList<String>();
		var world = scan().openWorld(Set.of());
		world.start(commands::add);
		world.playerRespawned(commands::add);
		var matching = new MixedModSession.BlockContext("minecraft:oak_log", Map.of("axis", "y"));
		var wrongState = new MixedModSession.BlockContext("minecraft:oak_log", Map.of("axis", "x"));
		var wrongBlock = new MixedModSession.BlockContext("minecraft:birch_log", Map.of("axis", "y"));
		long beforeSkip = world.revision();
		world.blockPlaced(wrongState, commands::add);
		world.blockBroken(wrongBlock, commands::add);
		world.blockUsed(wrongState, commands::add);
		assertEquals(beforeSkip, world.revision());
		assertEquals(1L, world.snapshot().getFirst().applied());
		assertEquals(0L, world.snapshot().getFirst().failed());
		world.blockPlaced(matching, commands::add);
		world.blockBroken(matching, commands::add);
		world.blockUsed(matching, command -> {
			if (command.equals("say click")) throw new IllegalStateException("failed command");
			commands.add(command);
		});
		assertEquals(5L, world.snapshot().getFirst().applied());
		assertEquals(1L, world.snapshot().getFirst().failed());
		world.stop(commands::add, ignored -> null);
		world.blockUsed(matching, commands::add);
		assertEquals(List.of("tellraw @s {\"text\":\"respawn\"}", "tag @s add placed", "tag @s add broken",
				"execute in minecraft:overworld run tellraw @s {\"text\":\"clicked\"}", "say done"), commands);
	}

	@Test
	void rejectsFractionalAbsoluteBlockPositionsAndPreservesVectorPositions() throws IOException {
		archive("fractional.mini", Map.of("miniworld.addon.json", """
				{"schemaVersion":1,"id":"fractional","events":{"Game.Start":[
				 {"action":"setBlock","block":"minecraft:gold_block","at":[0.5,64,0]}]}}
				"""));
		archive("vector.mini", Map.of("miniworld.addon.json", """
				{"schemaVersion":1,"id":"vector","events":{"Game.Start":[
				 {"action":"spawnEntity","entity":"minecraft:villager","at":[0.5,64.25,-1.25]},
				 {"action":"setBlock","block":"minecraft:gold_block","at":["^0.5","^-1","^1"]}]}}
				"""));
		var inventory = scan();
		assertEquals(UNREADABLE, pack(inventory, "fractional.mini").status());
		assertTrue(pack(inventory, "fractional.mini").detail().contains("integer"));
		var commands = new ArrayList<String>();
		inventory.activateWorld(commands::add);
		assertEquals(List.of("summon minecraft:villager 0.5 64.25 -1.25", "setblock ^0.5 ^-1 ^1 minecraft:gold_block"), commands);
	}

	@Test
	void associatesSidecarsAndPreservesGenericAndNativeDiscoveryPrecedence() throws IOException {
		String addon = simple("garden", "sidecar");
		Files.writeString(mods().resolve("raw.mworld"), "opaque original bytes");
		Files.writeString(mods().resolve("raw.mworld.miniworld.addon.json"), addon);
		Files.writeString(mods().resolve("opaque.mplugin"), "opaque plugin pack bytes");
		Files.writeString(mods().resolve("orphan.zip.miniworld.plugin.json"), "{}");
		archive("archive.zip", Map.of("miniworld.addon.json", simple("archive", "inside")));
		Files.writeString(mods().resolve("archive.zip.miniworld.addon.json"), simple("archive", "outside"));
		archive("generic.mini", Map.of("miniworld.addon.json", "{}", "forbric-world.json", """
				{"schemaVersion":1,"onWorldReady":["say generic"]}
				"""));
		archive("native.jar", Map.of("fabric.mod.json", "{}", "miniworld.addon.json", addon));
		var inventory = scan();
		assertEquals(5, inventory.packages().size());
		assertEquals(NATIVE_CANDIDATE, pack(inventory, "native.jar").status());
		assertEquals(ADAPTER_REQUIRED, pack(inventory, "opaque.mplugin").status());
		var commands = new ArrayList<String>();
		inventory.activateWorld(commands::add);
		assertEquals(List.of("tellraw @a {\"text\":\"outside\"}", "say generic", "tellraw @a {\"text\":\"sidecar\"}"), commands);
	}

	@Test
	void rejectsInvalidMappingsWithoutApplyingPartialActions() throws IOException {
		archive("dangling.mini", Map.of("miniworld.addon.json", """
				{"schemaVersion":1,"id":"dangling","events":{"Game.Start":[
				 {"action":"broadcast","text":"must not run"}, {"action":"giveItem","item":99,"target":"all"}]}}
				"""));
		archive("unsupported.zip", Map.of("miniworld.addon.json", """
				{"schemaVersion":1,"id":"unsupported","events":{"Game.Start":[{"action":"evalLua","text":"x"}]}}
				"""));
		archive("traversal.mini", Map.of("miniworld.addon.json", """
				{"schemaVersion":1,"id":"traversal","events":{"Game.Start":[{"action":"function","path":"../test.mcfunction"}]}}
				""", "../test.mcfunction", "say escaped"));
		archive("dual.zip", Map.of("miniworld.addon.json", "{}", "miniworld.plugin.json", "{}"));
		archive("duplicate.mplugin", Map.of("miniworld.plugin.json", """
				{"schemaVersion":1,"id":"duplicate","plugins":[{"id":"a"},{"id":"a"}],
				 "events":{"Game.Start":[{"action":"broadcast","text":"must not run"}]}}
				"""));
		archive("cadence.mplugin", Map.of("miniworld.plugin.json", """
				{"schemaVersion":1,"id":"cadence","events":{"Game.RunTime":{"every":20,"actions":[{"action":"setTime","time":0}]}},
				 "plugins":[{"id":"slow","events":{"Game.RunTime":{"every":40,"actions":[{"action":"setTime","time":0}]}}}]}
				"""));
		archive("good.zip", Map.of("miniworld.addon.json", simple("good", "good")));
		var inventory = scan();
		assertEquals(List.of("cadence.mplugin", "dangling.mini", "dual.zip", "duplicate.mplugin", "traversal.mini", "unsupported.zip"),
				inventory.packages().stream().filter(pack -> pack.status() == UNREADABLE)
						.map(pack -> pack.path().getFileName().toString()).toList());
		assertTrue(pack(inventory, "dangling.mini").detail().contains("99"));
		assertTrue(pack(inventory, "unsupported.zip").detail().contains("evalLua"));
		var commands = new ArrayList<String>();
		inventory.activateWorld(commands::add);
		assertEquals(List.of("tellraw @a {\"text\":\"good\"}"), commands);
	}

	@Test
	void aPluginCanBeDisabledViaTheExistingFileList() throws IOException {
		archive("plugins.mplugin", Map.of("miniworld.plugin.json", """
				{"schemaVersion":1,"id":"plugins","plugins":[{"id":"hello","events":{
				 "Game.Start":[{"action":"broadcast","text":"hello"}]}}]}
				"""));
		Files.writeString(instance.resolve(DisabledMods.FILE), "PLUGINS.MPLUGIN\n");
		try {
			assertEquals(Set.of(), DisabledMods.load(instance, mods()));
			var disabled = Set.copyOf(DisabledMods.switchedOff());
			var inventory = MixedModInventory.scan(mods(), path -> disabled.contains(path.getFileName().toString()));
			assertEquals(DISABLED, inventory.packages().getFirst().status());
			assertTrue(inventory.activateWorld(ignored -> { throw new AssertionError("disabled plugin dispatched"); }).isEmpty());
		} finally {
			DisabledMods.reset();
		}
	}

	private Path mods() throws IOException {
		return Files.createDirectories(instance.resolve("mods"));
	}

	private MixedModInventory scan() throws IOException {
		return MixedModInventory.scan(mods(), path -> false);
	}

	private static MixedModInventory.Package pack(MixedModInventory inventory, String name) {
		return inventory.packages().stream().filter(pack -> pack.path().getFileName().toString().equals(name))
				.findFirst().orElseThrow();
	}

	private static String simple(String id, String message) {
		return """
				{"schemaVersion":1,"id":"%s","events":{"Game.Start":[{"action":"broadcast","text":"%s"}]}}
				""".formatted(id, message);
	}

	private void archive(String name, Map<String, String> files) throws IOException {
		try (var zip = new ZipOutputStream(Files.newOutputStream(mods().resolve(name)))) {
			for (var entry : files.entrySet()) {
				zip.putNextEntry(new ZipEntry(entry.getKey()));
				zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
				zip.closeEntry();
			}
		}
	}
}
