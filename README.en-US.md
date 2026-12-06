# NeoForbric

[简体中文](README.md) | English

Install NeoForbric once to load mods, plugins, and add-ons from different ecosystems in a single Minecraft instance.

Put **every** file in **one** `mods/` folder. Mix Fabric, Forge, NeoForge, Quilt, LiteLoader, and Rift mods with Bukkit plugins, PocketMine `.phar` files, LeviLamina `.dll` files, and Mini World add-ons. NeoForbric opens each file, identifies its type, and loads it. The mods, plugins, and add-ons all run together in **the same world**.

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

Launch `26.2-forbric` and enter a world to use these extensions in a single save. For example, you can build a house with blocks from a Fabric mod and manage the area with commands from a Bukkit plugin.

## How startup loads your files

1. **Identify each file.** NeoForbric scans `mods/` and reads the manifests and metadata inside each package. A Fabric mod and a Bukkit plugin can both be `.jar` files, and each can be identified by its own manifest.
2. **Resolve dependencies.** The kernel determines the load order and calls each mod or plugin's entry point.
3. **Connect the extensions to the world.** Extensions use their own APIs. NeoForbric connects their content and events to the current world.

## Check what loaded

Open **Mods (Forbric)** from the title screen or pause menu to see the detected type and load status of each mod, plugin, and add-on. Select **Config** to open a mod's settings when available. Fabric configuration screens supplied through Mod Menu require Mod Menu to be installed.

Start with one build of each mod. If you put multiple builds of the same mod in the folder, `forbric-mods.txt` next to `mods/` records which one the loader chose.

## Troubleshooting

Run the installer with `--doctor` to check the environment before installation.

```bash
java -jar forbric-kernel-installer-0.3.0.jar --doctor
```

| Symptom | What to check |
| --- | --- |
| An extension is missing from the list or some features are unavailable | Check its detected type and load status in **Mods (Forbric)** or `.forbric-kernel/load-report.txt`, then check its dependencies. |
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
