# mc-tools

[![CI](https://github.com/warmthdawn/mc-tools/actions/workflows/ci.yml/badge.svg)](https://github.com/warmthdawn/mc-tools/actions/workflows/ci.yml)　[下载 0.2.0-rc.1 预发布版](https://github.com/warmthdawn/mc-tools/releases/tag/v0.2.0-rc.1) · [解压安装和升级](docs/release.md) · [支持范围](docs/host.md) · [插件接口](docs/plugins.md) · [变更记录](CHANGELOG.md) · [组件来源](NOTICE.md)

面向整合包开发 Agent 的本地工具。各命令独立使用，脚本使用同一套接口。游戏内能力由同一份 MC Bench Host 提供，目标环境为 Forge 1.20.1 和 NeoForge 1.21.1。各构建的实际支持范围见 [Host](docs/host.md)。

| 入口 | 职责 |
| --- | --- |
| [mcget](docs/mcget.md) | 项目、链接、版本、依赖和内容下载 |
| [mcenv](docs/mcenv.md) | 实例与本地模组、启动参数、进程和 Host 会话 |
| [mcrg](docs/mcrg.md) | 定位脚本、配置、资源、声明来源和归档内的引用 |
| [mcjava](docs/mcjava.md) | 按类、成员和签名定位 Java 定义和引用 |
| [mcdecomp](docs/mcdecomp.md) | 读取选定的源码、反编译实现或字节码 |
| [mcnbt](docs/mcnbt.md) | NBT、SNBT 和区域文件 |
| [mcquery](docs/mcquery.md) | 已加载的注册表、配方、模组、资源与脚本 API |
| [mcplay](docs/mcplay.md) | 玩家、当前世界、界面、操作和输入 |
| [mcwatch](docs/mcwatch.md) | 订阅和回看 Host 捕获的事件 |
| [mcctl](docs/mcctl.md) | 全局或区域持续加速、暂停、步进、恢复、命令和重载 |
| [mcdev](docs/mcdev.md) | 使用目标环境检查候选文件 |

## 配方从运行时查起

已连接目标 Host 时，从 `mcquery server recipe` 查当前加载的配方。用 `--output` 找获取途径，用 `--input` 找用途，配合 `--details` 展开原料和产物。脚本动态注册的配方可能没有任何对应文件。需要追踪来源、排查删除或定位编辑点时，再用 `mcrg` 查脚本、配置和资源。没有 Host 时只能报告文件证据。

## 快速开始

项目使用 Node.js 24.12+，不需要 npm 安装。mcget 和 mcenv 另需 Python 3.11+。mcrg 使用 PATH 中的 rg。Java 导航、反编译和 Host 构建需要 JDK 17 或 21。保留日常的 Git、rg、jq 和编辑工具。下面的命令从当前仓库根目录运行。

```sh
export PATH="$PWD/bin:$PATH"
export MC_HOME="/path/to/.minecraft"
export MC_PACK="$MC_HOME/versions/pack-name"
export MCTOOLS_CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/mc-tools"
mcenv inspect
mcenv mods --why create
mcrg -F -t script -C2 'minecraft:iron_ingot'
mcrg --files -t config
mcrg --ref minecraft:iron_ingot -t loot --nested --stats
```

MC_HOME 指共享的游戏库根目录，MC_PACK 指要读的实例。下载缓存和进程状态目录必须位于实例之外。若 Python 或 Java 不在 PATH 中，用 MCTOOLS_PYTHON 或 JAVA_HOME 显式指定。各命令都可以用 `--version` 或 `--version --json` 查看版本。仓库根目录的 build 和缓存不纳入 Git。发行包提供预构建 Host，直接使用 `mcenv host --install` 即可。

## 从源码运行测试 Host

```sh
node scripts/deps.mjs --mc-home "$MC_HOME"
node scripts/host.mjs --forge 47.4.20
node scripts/test-host.mjs --serve 300
```

deps 优先从本机游戏库与 Gradle 缓存读取固定版本的 ASM、SrgUtils、Gson 和 Vineflower。缺失时可加 --fetch 从 Maven 下载并核对 SHA-256。host 和 test-host 需要本地已有完整 Forge 1.20.1 共享库。--serve 在临时目录启动短时只读测试，用原版注册表和配方管理器加载 demo 数据。它不启动世界。复制输出里的 MCBENCH_DIR 到另一个终端，使用相同的 PATH。

```sh
export MCBENCH_DIR="/tmp/.../session"
mcquery session
mcquery server item --tag demo:test
mcquery server tag --registry item --entry minecraft:quartz
mcquery server recipe --output minecraft:stick --details
mcquery server recipe --input minecraft:oak_planks --limit 5
mcquery server recipe --input minecraft:oak_planks --unresolved opaque_ingredients
node examples/recipe.ts minecraft:netherite_sword_smithing minecraft:diamond_sword
printf 'example\ninvalid\n' | mcdev check - --path data/demo/functions/test.mcfunction
```

服务端配方按 nextCursor 配合 --cursor 续页，核对 partial 和 unresolved。收到 stale_query 应丢弃前面各页并从头重查。原料缺少公开列表时，按返回的原因单独列出待查的 ID 和实现类。展示产物不代表实际执行结果。见 [配方查询](docs/mcquery.md#服务端配方) 和 [修改概率的候选示例](examples/replace-recipe.ts)。

上例有意包含一行无效命令，mcdev 将报告第 2 行并退出 1。检查候选时请读 ok 和 status。退出码 3 表示 partial 或 unsupported，即使 errors 为 0 也有检查未完成。临时 Host 不含玩家、模组和脚本引擎。

要直接试用脚本接口，可用 [限时 Forge 测试会话](docs/host.md#限时脚本会话) 加载所选的真实脚本引擎与少量 Create 配方，无需登录。会话只代表明确载入的测试数据。

真实环境按 [Host 构建和安装](docs/host.md) 单独准备测试副本。选择需要的扩展，使用 mcenv 的 --bench 启动，具体登录和服务端条款见 [mcenv](docs/mcenv.md)。本地会话使用 Unix 套接字。玩家输入面向未对外开放的单人世界，专服提供服务器侧的环境查询与现场诊断。

特定整合包的适配可以直接写成[项目插件](docs/plugins.md)。在可信副本用 `--bench --plugins` 启动，编辑 `.mcbench/plugins/*.mjs` 或 `*.mts`，执行 `mcctl reload plugins`。Node.js 负责运行模块，Host 按声明读取数据。启动补丁 `*.startup.mjs` 需另加 `--startup-plugins` 并重启。项目插件无需构建或安装。

## 一条魔改路径

仓库内的 [minecraft-modpack Skill](.agents/skills/minecraft-modpack/SKILL.md) 说明如何选择证据、排查缺失与确认修改。命令和 SDK 可以单独使用。

1. 用 mcenv 确认实例与本地依赖，mcget 查发布项目与版本。先用 mcquery 核对 Host 和当前已加载的配方、注册表。
2. 拿实际 ID 用 mcrg 追查声明和脚本。查 Java 实现用 mcjava 定位后交给 mcdecomp。按需用 mcquery 查脚本阶段、回调和构造器。将候选交给 mcdev，检查 skipped。
3. 用普通编辑器和 Git 保存改动。在隔离副本中按内容选择 mcctl 重载或 mcenv 重启。先取 mcwatch 游标，再用 mcplay 做玩家操作并读取现场。
4. 需要重复的流程直接用 [JS / TS SDK](docs/sdk.md) 组合。工具返回来源、诊断和结果，脚本负责判断是否达到魔改目标。

## 运行检查

仓库内执行 `node scripts/test.mjs` 会跑 Python 与 Node 测试，包括私有套接字测试。需要 Python 3.11+、Node 24.12+、JDK、rg、可用的本机 Unix 套接字和上文的 Java 依赖。测试默认不加载个人实例的模组或脚本。

[跨整合包试用](docs/trials.md) 记录了 GregTech Leisure 单人世界中从锅炉供汽到合金炉产出青铜锭的实测，还包括四套 Forge 样本的隔离加载和另五套样本的只读检查。需要验证可选模块时，见 [Forge 集成测试](docs/host.md#集成测试)。[SDK 用法](docs/sdk.md) 说明如何组合不同的命令。可以直接运行 TypeScript 示例，严格类型检查另用 tsc。

## 开发约定

通用 Skill 只收录跨项目可复用的判断方法和公共接口。具体整合包的标识、操作步骤、界面布局和兼容补丁由对应项目维护。新增适配时，先核对当前会话实际提供的能力。

每个工具单独提交。仓库独立构建，不引用父目录里的研究原型。不要提交游戏文件、账号、存档、会话、下载缓存或构建结果。测试在临时目录进行，引用已有实例时只读。文件声明、加载结果、玩家观察分别标明来源。
