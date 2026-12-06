# NeoForbric

简体中文 | [English](README.en-US.md)

装一次 NeoForbric，就能在一个 Minecraft 实例里加载不同生态的模组、插件和附加包。

把**所有**文件放进**同一个** `mods/` 文件夹。你可以混放 Fabric、Forge、NeoForge、Quilt、LiteLoader 和 Rift 的模组，以及 Bukkit 插件、PocketMine 的 `.phar`、LeviLamina 的 `.dll` 和迷你世界附加包。NeoForbric 会打开每个文件，识别它的类型，然后加载它。所有模组、插件和附加包都在**同一个世界**里同时运行。

## 安装 NeoForbric

使用能读取标准 Minecraft `versions/` 目录的启动器，例如 PCL2。表中的文件名以 0.3.0 内核安装包为例。[上游 Forbric 发布页](https://github.com/Ray-T-r/Minecraft-Forbric-mod-loader/releases)

| 系统 | 所需文件和启动方式 |
| --- | --- |
| Windows | 把 `forbric-kernel-installer-0.3.0.jar` 和 `Forbric-Installer.bat` 放在同一个文件夹，打开 `.bat` 文件。 |
| macOS | 把 JAR 和 `Forbric-Installer.command` 放在同一个文件夹，打开 `.command` 文件。 |
| Linux | 运行 `java -jar forbric-kernel-installer-0.3.0.jar`。 |

1. 将 **Game directory** 设为启动器使用的 Minecraft 目录。常规安装将 **Built artifacts** 留空。
2. 点击 **Install**。安装器会下载依赖、准备游戏 JAR，并创建 `26.2-forbric` 启动配置。
3. 在启动器里选中 `26.2-forbric`。PCL2 可能把它显示为 Fabric，以便使用启动器自带的模组管理功能。

## 把文件放进同一个目录

启用版本隔离时，把文件放在 `.minecraft/versions/26.2-forbric/mods/`。共用游戏目录的实例使用该目录下的 `mods/`。模组需要的前置库也放在这里。

```text
mods/
├── example-fabric.jar
├── example-bukkit.jar
├── example-pocketmine.phar
└── example-levilamina.dll
```

运行 `26.2-forbric` 并进入世界，就能在一份存档里使用这些扩展提供的内容。例如，你可以用 Fabric 模组的方块建造房屋，再用 Bukkit 插件的命令管理这片区域。

## 启动时如何加载

1. **识别文件。** NeoForbric 扫描 `mods/` 并读取包内的清单和元数据。同样是 `.jar`，Fabric 模组和 Bukkit 插件也能按各自的清单识别。
2. **处理依赖。** 内核确定加载顺序，再调用每个模组或插件的入口。
3. **接入世界。** 各生态的扩展使用各自的 API，NeoForbric 把它们的内容和事件接入当前世界。

## 查看加载结果

在标题界面或暂停菜单打开 **Mods (Forbric)**，查看每个模组、插件和附加包的识别结果与加载状态。有设置界面的模组可以通过 **Config** 打开。通过 Mod Menu 提供设置界面的 Fabric 模组需要同时安装 Mod Menu。

建议每个模组先放一个构建版本。如果目录里有同一个模组的多个构建，可在 `mods/` 旁边的 `forbric-mods.txt` 查看加载器选了哪一个。

## 排查问题

安装前可用 `--doctor` 检查环境。

```bash
java -jar forbric-kernel-installer-0.3.0.jar --doctor
```

| 现象 | 检查位置 |
| --- | --- |
| 扩展没有出现在列表里，或部分功能没生效 | 在 **Mods (Forbric)** 或 `.forbric-kernel/load-report.txt` 查看识别和加载状态，再核对前置库。 |
| 游戏崩溃 | 从 `crash-reports/` 收集完整报告。如果有 `.forbric-kernel/crash-analysis.txt`，查看其中涉及的模组。 |
| 0.3.0 上的 NeoForge 版 Sodium 启动崩溃 | 尝试安装 Fabric API，或者把 Sodium 和依赖它的模组一并换成 Fabric 版。 |
| 专用服务器在启动时停止 | 在日志中查看兼容策略点名的扩展及其依赖。 |

更新时，在同一个游戏目录运行对应版本的安装器。卸载隔离实例时，先备份世界、模组和设置，再删除 `versions/26.2-forbric/`。

反馈问题时，请附上 Minecraft 版本、NeoForbric 构建版本、`mods/` 文件列表和相关日志。[问题区](https://github.com/DaFeiMao233/Minecraft-Neo-Forbric-mod-loader/issues)

## 开发

使用 JDK 25+ 和 Python 3.9+，在仓库根目录启动开发客户端或本地服务端。Windows 上用 `py` 替换 `python3`。

```bash
python3 tools/dev.py client
python3 tools/dev.py server --accept-eula
```

开发入口把实例放在 `forbric-kernel/.dev/`。仅构建内核引导侧时，可用 JDK 21 或更高版本，在 `forbric-kernel/` 下运行 `./gradlew build`。运行时和集成测试需要预先准备游戏构件。[内核开发指南](forbric-kernel/run/README.md)

- 启动顺序、Mixin 适配和事件桥。[架构说明](introduction.zh-CN.md)
- 引导侧与游戏侧的类加载、模组目录和兼容契约。[内核 README](forbric-kernel/README.zh-CN.md)
- 模组兼容性结果和复现记录。[已知模组故障](MOD_TEST_FAILURES.md)

## 许可证

Apache-2.0。[LICENSE](LICENSE) · [NOTICE](NOTICE)

本项目独立于 Mojang、FabricMC、MinecraftForge 和 NeoForged。仓库中的大部分代码由 AI 智能体生成。Fabric Loader 的署名和项目使用的映射边界见相关文档。[署名](forbric-loader/CREDITS.md) · [映射说明](forbric-loader/MAPPINGS.md)
