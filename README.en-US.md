# NeoForbric

[简体中文](README.md) | English

Install NeoForbric once to load mods, plugins, and add-ons from different ecosystems in a single Minecraft instance.

Put **every** file in **one** `mods/` folder. Mix Fabric, Forge, NeoForge, Quilt, LiteLoader, and Rift mods with Bukkit plugins, PocketMine `.phar` files, LeviLamina `.dll` files, and Mini World add-ons and plugin packs. NeoForbric opens each file, identifies its type, and loads it. The mods, plugins, and add-ons all run together in **the same world**.

## Install NeoForbric

Use a launcher that reads the standard Minecraft `versions/` layout, such as PCL2. The filenames below are from the 0.3.0 kernel installer package. [Upstream Forbric releases](https://github.com/Ray-T-r/Minecraft-Forbric-mod-loader/releases)

| System | Files and launch method |
| --- | --- |
| Windows | Keep `forbric-kernel-installer-0.3.0.jar` and `Forbric-Installer.bat` in the same folder. Open the `.bat` file. |
| macOS | Keep the JAR and `Forbric-Installer.command` in the same folder. Open the `.command` file. |
| Linux | Run `java -jar forbric-kernel-installer-0.3.0.jar`. |

1. Set **Game directory** to the Minecraft directory used by your launcher. Leave **Built artifacts** blank for a standard installation.
2. Select **Install**. The installer downloads dependencies, prepares the game JAR, and creates the `26.2-forbric` launcher profile.
3. Select `26.2-forbric` in your launcher. PCL2 may display it as Fabric so its mod management tools are available for that profile.

## Put the files in one folder

With version isolation, put the files in `.minecraft/versions/26.2-forbric/mods/`. For an instance that shares a game directory, use the `mods/` folder in that directory. Put any libraries your mods depend on in the same folder.

```text
mods/
├── example-fabric.jar
├── example-bukkit.jar
├── example-pocketmine.phar
└── example-levilamina.dll
```

Launch `26.2-forbric` and enter a world. For example, you can build with blocks from a Fabric mod and run area-management commands declared by a Bukkit package's world bridge.

## How startup loads your files

1. **Identify each file.** NeoForbric scans `mods/` and reads the manifests and metadata inside each package. A Fabric mod and a Bukkit plugin can both be `.jar` files, and each can be identified by its own manifest.
2. **Resolve dependencies.** The native loaders handle Fabric and NeoForge entry points and dependencies. World bridges declare required dependencies with `requires` and ordering preferences with `loadAfter`.
3. **Connect the extensions to the world.** Configured bridges run commands on the current Minecraft server at world startup, shutdown, player join, player leave, or a specified tick interval.

### Configure a world bridge

Put `forbric-world.json` at the root of an archive or place a matching file alongside the package, such as `rooms.phar.forbric-world.json`. The sidecar takes precedence when both files exist.

```json
{
  "schemaVersion": 2,
  "id": "rooms",
  "onWorldReady": ["scoreboard objectives add rooms_tick dummy"],
  "onPlayerJoin": ["tag @s add rooms_visitor"],
  "onPlayerLeave": ["tag @s remove rooms_visitor"],
  "onTick": { "every": 200, "commands": ["scoreboard players add #timer rooms_tick 1"] },
  "onWorldStop": ["scoreboard objectives remove rooms_tick"]
}
```

`requires` accepts another bridge's `id`, `fabric:<modid>`, or `neoforge:<modid>`. This includes aliases a Fabric mod declares through `provides`. `loadAfter` orders bridges that are ready to run. In player hooks, `@s` refers to the player. At shutdown, the bridge runs `onPlayerLeave` for players still online before running `onWorldStop`.

Archives can reference packaged command files with an action such as `{"function":"functions/setup.mcfunction"}`. Bridges share a budget of 256 scheduled commands per server tick. Batches that exceed the remaining budget wait for a later tick. Existing `schemaVersion: 1` world-start manifests still work.

## Mini World add-ons and plugin packs

NeoForbric reads each package's mapping manifest, resolves resource aliases to Minecraft IDs, and translates events and actions into server commands in the current Minecraft world. Add-ons configure map interactions, blocks, and creatures. Plugin packs can group features such as greetings, scoring, and teleportation into ordered modules and share a world and dependencies with Fabric, NeoForge, and other bridge packages. When porting a package, use the manifest to describe behavior and supply textures, models, audio, and structure data through Minecraft resource packs, data packs, or mods.

### Package discovery and manifest selection

| Package | Manifest at ZIP root | Sidecar example | Detected format |
| --- | --- | --- | --- |
| Add-on | `miniworld.addon.json` | `garden.mworld.miniworld.addon.json` | `MINIWORLD`. `.mini` and `.mworld` are filename hints. |
| Plugin pack | `miniworld.plugin.json` | `visitors.mplugin.miniworld.plugin.json` | `MINIWORLD_PLUGIN`. `.mplugin` is a NeoForbric naming convention. |

Put the package and its sidecar in `mods/`. ZIP archives can use `.zip` or one of the package suffixes above. Original files can keep their names and use `<full filename>.miniworld.addon.json` or `<full filename>.miniworld.plugin.json` alongside them. A sidecar applies to its matching file and has no standalone entry.

Fabric and NeoForge candidates go through native discovery. For other packages, NeoForbric checks the `forbric-world.json` sidecar, the embedded `forbric-world.json`, the Mini World sidecar, and the embedded Mini World manifest, in that order. Both Mini World manifests at the selected priority produce `UNREADABLE`. A package identified by its suffix alone shows `ADAPTER_REQUIRED` until a mapping manifest is available.

### Manifest and resource mappings

Both manifests use `schemaVersion: 1` and a unique package `id`. IDs start with a lowercase letter, are up to 64 characters long, and allow lowercase letters, digits, `_`, `.`, and `-`. `requires` accepts other bridge IDs, `fabric:<modid>`, and `neoforge:<modid>`. `loadAfter` orders bridges that are ready to run.

`mappings` groups aliases by resource type. An action can use an alias, a non-negative numeric ID, or a direct `namespace:path`. Numeric ID `101` looks up the JSON key `"101"`. The target resource must be present in Minecraft, an installed data pack, or a loaded mod.

| Mapping group | Minecraft target example | Used for |
| --- | --- | --- |
| `blocks` | `minecraft:oak_log[axis=y]` | Placement, filling, block conditions |
| `items` | `minecraft:bread` | Giving and clearing items |
| `entities` | `minecraft:villager` | Summoning entities |
| `effects` | `minecraft:speed` | Applying and clearing effects |
| `sounds` | `minecraft:block.bell.use` | Playing sounds |
| `particles` | `minecraft:end_rod` | Spawning particles |
| `recipes` | `minecraft:torch` | Unlocking recipes |
| `structures` | `village:hut` | Placing structure templates |
| `dimensions` | `minecraft:overworld` | Selecting an action's dimension |

A plugin pack's `plugins` array contains 1 to 32 modules. Each module has a unique `id`, optional `mappings` and `events`, and inherits the package's aliases. A module override applies to the same alias in the same resource group and only within that module. Each event runs the root actions followed by modules in declaration order. `Game.End` runs modules in reverse order followed by the root actions. Dependencies and command limits apply to the package as a whole.

### Event mappings

| Mini World manifest key | World bridge key | Execution context |
| --- | --- | --- |
| `Game.Start` | `onWorldReady` | Server world is ready |
| `Game.End` | `onWorldStop` | Server is stopping, after leave actions for online players |
| `Game.AnyPlayer.EnterGame`, `Player.EnterGame` | `onPlayerJoin` | A player joins, with that player as `@s` |
| `Game.AnyPlayer.LeaveGame`, `Player.LeaveGame` | `onPlayerLeave` | A player leaves, with that player as `@s` |
| `Game.RunTime` | `onTick` | At a specified server tick interval |
| `Player.Revive` | `onPlayerRespawn` | A player respawns, with that player as `@s` |
| `Block.PlaceBy` | `onBlockPlace` | A player places a block, with the origin at the event block's center |
| `Block.DestroyBy` | `onBlockBreak` | Before a player breaks a block, with the origin at the event block's center |
| `Player.ClickBlock` | `onBlockUse` | A player right-clicks a block with the main hand, with the origin at the event block's center |

Event names are case-sensitive. Use one alias per join or leave event in each root manifest or module. Events contain arrays of actions. `Game.RunTime` uses `{"every":200,"actions":[...]}` and accepts an interval of 1 to 72,000 game ticks. All timers in one package share an interval. The instance-wide budget is 256 scheduled commands per tick.

In block events, `@s` is the player who triggered the event. `ifBlock` matches the block ID and state captured by the event and skips the action when they do not match. `dimension` switches the action's dimension with `execute in` while the condition uses the original event block. `Block.DestroyBy` runs before vanilla removes the block, so a write to the same position may be overwritten by the break operation.

`at`, `from`, and `to` accept triplets of absolute numbers, relative `~` coordinates, or three local `^` coordinates. Absolute coordinates must be integers for block placement, removal, filling, and placing structure templates. Other coordinates can be fractional. Actions with a `target` accept `self`, `all`, or `nearest`, which map to `@s`, `@a`, and `@p`. Player and block events default to `self`. World and timer events default to `all`.

### Action mappings

| `action` | Fields | Minecraft command |
| --- | --- | --- |
| `setBlock` | `block`, `at` | `setblock` |
| `removeBlock` | `at` | `setblock` with `minecraft:air` |
| `fillBlocks` | `block`, `from`, `to` | `fill` |
| `spawnEntity` | `entity`, `at` | `summon` |
| `loadStructure` | `structure`, `at` | `place template` |
| `giveItem` | `item`, optional `target` and `count`, 1 by default, range 1–1,024 | `give` |
| `clearItem` | `item`, optional `target` and `count`. Omit count to clear all matching items. | `clear` |
| `applyEffect` | `effect`, optional `target`, `seconds`, and `amplifier`. Defaults to 30 seconds and amplifier 0. | `effect give` |
| `clearEffect` | `effect`, optional `target` | `effect clear` |
| `unlockRecipe` | `recipe`, optional `target` | `recipe give` |
| `playSound` | `sound`, optional `target` and `at`. Uses the current origin by default. | `playsound` on the `master` channel |
| `particle` | `particle`, `at`, optional `count`, 1 by default, range 1–1,024 | `particle` |
| `teleport` | `at`, optional `target` | `tp` |
| `setWeather` | `weather`, one of `clear`, `rain`, and `thunder` | `weather` |
| `setTime` | `time`, a non-negative tick count or `day`, `noon`, `night`, or `midnight` | `time set` |
| `createScore` | `objective` | `scoreboard objectives add`, type `dummy` |
| `removeScore` | `objective` | `scoreboard objectives remove` |
| `setScore` | `objective`, integer `value`, optional `target` | `scoreboard players set` |
| `addScore` | `objective`, non-negative integer `value`, optional `target` | `scoreboard players add` |
| `addTag` | `tag`, optional `target` | `tag … add` |
| `removeTag` | `tag`, optional `target` | `tag … remove` |
| `message` | `text`, optional `target` | `tellraw` with a JSON text component |
| `broadcast` | `text` | `tellraw @a` |
| `title` | `text`, optional `target` | `title … title` |
| `function` | `path`, a relative `.mcfunction` path inside the archive | Expands commands in file order, skipping comments and blank lines |

Use UTF-8 manifests up to 16 KiB. Packaged command files can be up to 64 KiB, and paths cannot use `..` to leave the archive. The root and its modules can expand to at most 64 commands per event, with a maximum of 1,024 characters per command. Port existing Lua behavior to the actions above or to a packaged `.mcfunction`. A validation error prevents the entire package from loading and appears in **Packages**.

### Example

Save this manifest as `garden.mworld.miniworld.addon.json` next to `garden.mworld`. It places a gold block at world start and displays a message when the player right-clicks that block with the main hand.

```json
{
  "schemaVersion": 1,
  "id": "garden",
  "mappings": {
    "blocks": {"101": "minecraft:gold_block"},
    "dimensions": {"surface": "minecraft:overworld"}
  },
  "events": {
    "Game.Start": [
      {"action": "setBlock", "block": 101, "at": [8, 64, 10], "dimension": "surface"}
    ],
    "Player.ClickBlock": [
      {"action": "message", "ifBlock": 101, "text": "You found the garden entrance"}
    ]
  }
}
```

Put this manifest at the root of the `visitors.mplugin` ZIP as `miniworld.plugin.json`. `visitors` loads after `garden`. The welcome module uses the package's bread mapping and the tour module uses its own apple mapping.

```json
{
  "schemaVersion": 1,
  "id": "visitors",
  "requires": ["garden"],
  "mappings": {"items": {"snack": "minecraft:bread"}},
  "plugins": [
    {
      "id": "welcome",
      "events": {"Player.EnterGame": [{"action": "giveItem", "item": "snack", "count": 2}]}
    },
    {
      "id": "tour",
      "mappings": {"items": {"snack": "minecraft:apple"}},
      "events": {"Player.EnterGame": [{"action": "giveItem", "item": "snack"}]}
    }
  ]
}
```

Both packages share one Minecraft world. Open **Mods (Forbric) → Packages** to see their format, dependencies, and command outcomes. To disable a package on the next launch, list its filename in `forbric-disabled.txt` or add `.disabled` to its filename.

## Check what loaded

Open **Mods (Forbric) → Packages** from the title screen or pause menu to filter packages by filename, detected format, or status. Details include bridge IDs, command results, and missing dependencies. The disk report updates after the scan and when the world starts or stops. Select **Config** to open a native mod's settings when available. Fabric configuration screens supplied through Mod Menu require Mod Menu to be installed.

Start with one build of each mod. If you put multiple builds of the same mod in the folder, `forbric-mods.txt` next to `mods/` records which one the loader chose.

## Troubleshooting

Run the installer with `--doctor` to check the environment before installation.

```bash
java -jar forbric-kernel-installer-0.3.0.jar --doctor
```

| Symptom | What to check |
| --- | --- |
| An extension is missing from the list or some features are unavailable | Check **Packages** or `.forbric-kernel/mixed-mods.json`. See `.forbric-kernel/load-report.txt` for native mod issues. |
| The game crashes | Collect the full report from `crash-reports/`. If `.forbric-kernel/crash-analysis.txt` is present, check which mods it lists. |
| The NeoForge build of Sodium crashes on 0.3.0 | Try installing Fabric API, or use the Fabric builds of Sodium and the mods that depend on it. |
| A dedicated server stops during startup | Check the log for the extension and dependency named by the compatibility policy. |

To update, run the matching installer against the same game directory. To remove an isolated profile, back up its worlds, mods, and settings before deleting `versions/26.2-forbric/`.

When reporting an issue, include the Minecraft version, the NeoForbric build, the contents of `mods/`, and the relevant logs. [Issues](https://github.com/DaFeiMao233/Minecraft-Neo-Forbric-mod-loader/issues)

## Development

Use JDK 25+ and Python 3.9+ to launch a development client or local server from the repository root. On Windows, use `py` in place of `python3`.

```bash
python3 tools/dev.py client
python3 tools/dev.py server --accept-eula
```

The development launcher keeps its instances under `forbric-kernel/.dev/`. For the kernel's boot-side build, run `./gradlew build` in `forbric-kernel/` with JDK 21 or later. Runtime and integration tests depend on staged game artifacts. [Kernel development guide](forbric-kernel/run/README.md)

- Startup order, Mixin adaptation, and event bridges. [Architecture overview](introduction.md)
- Boot and game class loaders, the mod catalog, and compatibility contracts. [Kernel README](forbric-kernel/README.md)
- Mod compatibility findings and reproduction notes. [Known mod failures](MOD_TEST_FAILURES.md)

## License

Apache-2.0. [LICENSE](LICENSE) · [NOTICE](NOTICE)

This project is independent of Mojang, FabricMC, MinecraftForge, and NeoForged. Most of the code in this repository was generated by AI agents. See the attribution and mapping notes for Fabric Loader and the project. [Credits](forbric-loader/CREDITS.md) · [Mappings](forbric-loader/MAPPINGS.md)
