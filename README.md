# mc-tools

[![CI](https://github.com/warmthdawn/mc-tools/actions/workflows/ci.yml/badge.svg)](https://github.com/warmthdawn/mc-tools/actions/workflows/ci.yml)　[下载预发布版](https://github.com/warmthdawn/mc-tools/releases/tag/v0.2.0-rc.2) · [安装与升级](docs/release.md) · [Agent Skill](.agents/skills/minecraft-modpack/SKILL.md) · [JS / TS SDK](docs/sdk.md)

面向开发者和 Agent 的 Minecraft 整合包工具。离线可以搜脚本、查模组依赖和读 JAR。连接游戏中的 MC Bench Host 后，可以查实际加载的配方、检查脚本、操作界面并验证改动。

Host 支持 **Forge 1.20.1** 和 **NeoForge 1.21.1**。工具运行在 macOS 和 Linux，使用 Node.js 24.12+、Python 3.11+ 和 ripgrep。

## 快速开始

下载 [mc-tools-0.2.0-rc.2.zip](https://github.com/warmthdawn/mc-tools/releases/download/v0.2.0-rc.2/mc-tools-0.2.0-rc.2.zip)，解压后在工具目录运行。将 `MC_PACK` 改成包含 `mods/` 的实例目录。

```sh
export PATH="$PWD/bin:$PATH"
export MC_PACK="/path/to/instance"
mcenv inspect
mcrg -F -t script 'minecraft:iron_ingot' --limit 10
```

要查铁锭在当前整合包里怎么获得、能做什么，先[连接游戏](docs/host.md#连接游戏)，再运行以下命令。

```sh
mcquery server recipe --output minecraft:iron_ingot --limit 5
mcquery server recipe --input minecraft:iron_ingot --limit 5
```

## 按任务查文档

| 任务 | 工具 |
| --- | --- |
| 查找模组、版本、下载地址 | [mcget](docs/mcget.md) |
| 管理本地模组、启动客户端或专服、排查崩溃 | [mcenv](docs/mcenv.md) |
| 在文件和归档中定位脚本、配置和资源 | [mcrg](docs/mcrg.md) |
| 找 Java 调用点、Mixin 和具体实现 | [mcjava](docs/mcjava.md) · [mcdecomp](docs/mcdecomp.md) |
| 读存档、比较 NBT | [mcnbt](docs/mcnbt.md) |
| 查运行时配方、标签、注册表和脚本 API | [mcquery](docs/mcquery.md) |
| 检查脚本、数据包和资源包改动 | [mcdev](docs/mcdev.md) |
| 读手持物品、操作容器、观察事件 | [mcplay](docs/mcplay.md) · [mcwatch](docs/mcwatch.md) |
| 重载数据、暂停世界、给机器加速 | [mcctl](docs/mcctl.md) |
| 为项目补充界面、机器或配方读取器 | [Node.js 插件](docs/plugins.md) |
