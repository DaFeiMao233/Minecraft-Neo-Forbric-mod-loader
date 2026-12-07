# NeoForbric

简体中文 | [English](README.en-US.md)

装一次 NeoForbric，就能在一个 Minecraft 实例里加载不同生态的模组、插件和附加包。

把**所有**文件放进**同一个** `mods/` 文件夹。你可以混放 Fabric、Forge、NeoForge、Quilt、LiteLoader 和 Rift 的模组，以及 Bukkit 插件、PocketMine 的 `.phar`、LeviLamina 的 `.dll` 和迷你世界附加包及插件包。NeoForbric 会打开每个文件，识别它的类型，然后加载它。所有模组、插件和附加包都在**同一个世界**里同时运行。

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

运行 `26.2-forbric` 并进入世界。例如，可以用 Fabric 模组提供的方块建房，再让配置了世界桥接的 Bukkit 插件包执行区域管理命令。

## 启动时如何加载

1. **识别文件。** NeoForbric 扫描 `mods/` 并读取包内的清单和元数据。同样是 `.jar`，Fabric 模组和 Bukkit 插件也能按各自的清单识别。
2. **处理依赖。** Fabric 和 NeoForge 模组由原加载器处理入口和依赖。世界桥接包用 `requires` 声明硬依赖，用 `loadAfter` 调整顺序。
3. **接入世界。** 已配置的桥接包在当前 Minecraft 服务端执行命令，可响应世界启动、关闭、玩家进出和定时事件。

### 给扩展包配置世界桥接

把 `forbric-world.json` 放在归档根目录，或者在包旁放一个同名附属文件，例如 `rooms.phar.forbric-world.json`。两个文件同时存在时优先用附属文件。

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

`requires` 可以引用其他桥接包的 `id`、`fabric:<modid>` 或 `neoforge:<modid>`，也支持 Fabric 模组通过 `provides` 声明的别名。`loadAfter` 只调整已就绪桥接包的顺序。玩家钩子里的 `@s` 指该玩家，关闭世界时会先为仍在线的玩家执行 `onPlayerLeave`，再执行 `onWorldStop`。

归档包可以在动作列表里用 `{"function":"functions/setup.mcfunction"}` 引用包内的命令文件。所有桥接包共用每刻 256 条定时命令的额度，排不下的整批命令延后执行。旧版 `schemaVersion: 1` 的 `onWorldReady` 仍可用。

## 迷你世界附加包与插件包

NeoForbric 读取包的映射清单，把资源别名解析为 Minecraft ID，再把事件和动作转换为当前 Minecraft 世界里的服务端命令。附加包用于配置地图互动、方块和生物。插件包还可以将迎宾、计分、传送等功能拆成有序模块，并与 Fabric、NeoForge 模组和其他桥接包共用世界与依赖关系。迁移原包时，清单负责描述行为，贴图、模型、音频与结构等资源由 Minecraft 资源包、数据包或模组提供。

### 放置文件与选择清单

| 包类型 | ZIP 根目录清单 | 相邻清单示例 | 格式识别 |
| --- | --- | --- | --- |
| 附加包 | `miniworld.addon.json` | `garden.mworld.miniworld.addon.json` | `MINIWORLD`。`.mini`、`.mworld` 是文件名提示。 |
| 插件包 | `miniworld.plugin.json` | `visitors.mplugin.miniworld.plugin.json` | `MINIWORLD_PLUGIN`。`.mplugin` 是 NeoForbric 的文件名约定。 |

把包和相邻清单一起放进 `mods/`。ZIP 可使用 `.zip` 或上表的包后缀。原始文件也可以保留原文件名，在它旁边放 `<完整文件名>.miniworld.addon.json` 或 `<完整文件名>.miniworld.plugin.json`。相邻清单绑定到对应原包，单独放置的清单不参与加载。

原生 Fabric 和 NeoForge 候选仍由对应的加载器处理。其余包依次查找相邻 `forbric-world.json`、归档根目录 `forbric-world.json`、相邻迷你世界清单、归档根目录迷你世界清单。选中的优先级同时提供附加包和插件包清单时，扫描结果为 `UNREADABLE`。仅凭后缀识别出的包会显示 `ADAPTER_REQUIRED`，补齐映射清单后才会执行。

### 清单结构与资源映射

两种清单都使用 `schemaVersion: 1` 和唯一包 `id`。ID 以小写字母开头，最多 64 字符，可使用小写字母、数字、`_`、`.` 和 `-`。`requires` 可引入其他桥接包或 `fabric:<modid>`、`neoforge:<modid>`。`loadAfter` 只调整已就绪桥接包的顺序。

`mappings` 按资源类型存放别名。动作既能引用别名或非负整数编号，也能直接提供 `命名空间:路径`。编号 `101` 引用 JSON 对象里的键 `"101"`。目标资源由当前实例的原版、数据包或已加载模组提供。

| 映射组 | Minecraft 目标示例 | 使用位置 |
| --- | --- | --- |
| `blocks` | `minecraft:oak_log[axis=y]` | 放置、填充、事件方块条件 |
| `items` | `minecraft:bread` | 发放、清除物品 |
| `entities` | `minecraft:villager` | 生成实体 |
| `effects` | `minecraft:speed` | 添加、清除状态效果 |
| `sounds` | `minecraft:block.bell.use` | 播放声音 |
| `particles` | `minecraft:end_rod` | 生成粒子 |
| `recipes` | `minecraft:torch` | 解锁配方 |
| `structures` | `village:hut` | 放置结构模板 |
| `dimensions` | `minecraft:overworld` | 指定动作执行维度 |

插件包的 `plugins` 包含 1 到 32 个模块。每个模块有独立 `id`，可选 `mappings` 和 `events`，并继承包级映射。局部映射覆盖同组同名别名，作用域限于该模块。同一事件先执行根级动作，再按 `plugins` 顺序执行模块动作。`Game.End` 先按模块逆序执行，再执行根级动作。依赖声明与命令额度以整个包为单位。

### 事件映射

| 迷你世界清单键 | 世界桥接键 | 执行时机与上下文 |
| --- | --- | --- |
| `Game.Start` | `onWorldReady` | 服务端世界就绪 |
| `Game.End` | `onWorldStop` | 服务端停止前，在线玩家的离开动作之后 |
| `Game.AnyPlayer.EnterGame`、`Player.EnterGame` | `onPlayerJoin` | 玩家加入，`@s` 为该玩家 |
| `Game.AnyPlayer.LeaveGame`、`Player.LeaveGame` | `onPlayerLeave` | 玩家离开，`@s` 为该玩家 |
| `Game.RunTime` | `onTick` | 按服务端游戏刻调度 |
| `Player.Revive` | `onPlayerRespawn` | 玩家重生，`@s` 为该玩家 |
| `Block.PlaceBy` | `onBlockPlace` | 玩家放置方块，原点在事件方块中心 |
| `Block.DestroyBy` | `onBlockBreak` | 玩家破坏方块前，原点在事件方块中心 |
| `Player.ClickBlock` | `onBlockUse` | 玩家用主手右键交互方块，原点在事件方块中心 |

`events` 的键区分大小写。同一个根清单或模块中，进出事件各选一种写法。每个事件用动作数组。`Game.RunTime` 使用 `{"every":200,"actions":[...]}`，`every` 取 1 至 72,000 个游戏刻。包内所有定时动作共用该间隔，整个实例沿用每刻 256 条定时命令的调度上限。

方块事件中的 `@s` 指事件玩家。`ifBlock` 使用事件发生时采集的方块 ID 和状态，条件不匹配时跳过动作。`dimension` 通过 `execute in` 切换动作的执行维度，条件仍以事件方块为准。`Block.DestroyBy` 在原版移除方块前执行，原版破坏流程可能覆盖动作在该坐标写入的方块。

`at`、`from`、`to` 都接受三元坐标，可使用绝对数字、`~` 相对坐标或一整组 `^` 局部坐标。放置、移除、填充方块和放置结构模板要求绝对坐标为整数，其余位置可使用小数。可指定 `target` 的动作支持 `self`、`all`、`nearest`，分别映射为 `@s`、`@a`、`@p`。玩家和方块事件默认 `self`，世界和定时事件默认 `all`。

### 动作映射

| `action` | 字段 | Minecraft 命令 |
| --- | --- | --- |
| `setBlock` | `block`、`at` | `setblock` |
| `removeBlock` | `at` | `setblock`，目标方块为 `minecraft:air` |
| `fillBlocks` | `block`、`from`、`to` | `fill` |
| `spawnEntity` | `entity`、`at` | `summon` |
| `loadStructure` | `structure`、`at` | `place template` |
| `giveItem` | `item`、可选 `target` 和 `count`，默认 1，范围 1–1,024 | `give` |
| `clearItem` | `item`、可选 `target` 和 `count`，省略数量时清除全部匹配物品 | `clear` |
| `applyEffect` | `effect`、可选 `target`、`seconds` 和 `amplifier`，默认 30 秒和 0 级放大值 | `effect give` |
| `clearEffect` | `effect`、可选 `target` | `effect clear` |
| `unlockRecipe` | `recipe`、可选 `target` | `recipe give` |
| `playSound` | `sound`、可选 `target` 和 `at`，位置默认当前原点 | `playsound`，使用 `master` 声道 |
| `particle` | `particle`、`at`、可选 `count`，默认 1，范围 1–1,024 | `particle` |
| `teleport` | `at`、可选 `target` | `tp` |
| `setWeather` | `weather` 取 `clear`、`rain` 或 `thunder` | `weather` |
| `setTime` | `time` 取非负刻数或 `day`、`noon`、`night`、`midnight` | `time set` |
| `createScore` | `objective` | `scoreboard objectives add`，类型为 `dummy` |
| `removeScore` | `objective` | `scoreboard objectives remove` |
| `setScore` | `objective`、整数 `value`、可选 `target` | `scoreboard players set` |
| `addScore` | `objective`、非负整数 `value`、可选 `target` | `scoreboard players add` |
| `addTag` | `tag`、可选 `target` | `tag … add` |
| `removeTag` | `tag`、可选 `target` | `tag … remove` |
| `message` | `text`、可选 `target` | `tellraw`，文本转成 JSON 组件 |
| `broadcast` | `text` | `tellraw @a` |
| `title` | `text`、可选 `target` | `title … title` |
| `function` | `path`，归档内相对 `.mcfunction` 路径 | 按文件顺序展开命令，跳过注释和空行 |

清单使用 UTF-8，上限 16 KiB。包内命令文件上限 64 KiB，禁止使用 `..` 跳出归档路径。根清单和全部模块合并后，每个事件最多 64 条命令，单条上限 1,024 字符。已有的 Lua 行为可改写为表中的动作或归档中的 `.mcfunction`。清单错误会使整个包停止在扫描阶段，并在 **Packages** 中显示原因。

### 示例

将下面的清单保存为 `garden.mworld.miniworld.addon.json`，放在 `garden.mworld` 旁边。启动时放置金块，主手右键该方块时向玩家显示提示。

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
      {"action": "message", "ifBlock": 101, "text": "已到达花园入口"}
    ]
  }
}
```

将下面的清单放在 `visitors.mplugin` 的 ZIP 根目录，文件名为 `miniworld.plugin.json`。`visitors` 等待 `garden` 后启动，迎宾模块使用包级面包映射，导览模块使用自己的苹果映射。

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

两个包共用同一个 Minecraft 世界。在 **Mods (Forbric) → Packages** 中可查看其格式、依赖与命令结果。可在 `forbric-disabled.txt` 列出包文件名，或给包文件名加上 `.disabled`，下次启动时停用该包。

## 查看加载结果

在标题界面或暂停菜单打开 **Mods (Forbric) → Packages**，按文件名、格式或状态筛选混装包。详情会显示桥接 ID、命令结果和缺失依赖。磁盘上的诊断报告会在扫描结束、世界启动和关闭时更新。原生模组的设置可通过 **Config** 打开。通过 Mod Menu 提供设置界面的 Fabric 模组需要同时安装 Mod Menu。

建议每个模组先放一个构建版本。如果目录里有同一个模组的多个构建，可在 `mods/` 旁边的 `forbric-mods.txt` 查看加载器选了哪一个。

## 排查问题

安装前可用 `--doctor` 检查环境。

```bash
java -jar forbric-kernel-installer-0.3.0.jar --doctor
```

| 现象 | 检查位置 |
| --- | --- |
| 扩展没有出现在列表里，或部分功能没生效 | 先看 **Packages** 或 `.forbric-kernel/mixed-mods.json`。原生模组问题查看 `.forbric-kernel/load-report.txt`。 |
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
