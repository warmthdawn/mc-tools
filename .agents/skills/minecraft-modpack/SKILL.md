---
name: minecraft-modpack
description: 使用 mc-tools 开发和排查 Minecraft 整合包。用于核对依赖、追查配方和资源来源、定位 Java 与 Mixin 实现、修改脚本或数据包，以及验证运行结果和玩家操作。
---

# 整合包开发

用 `mcenv inspect` 核对 `MC_PACK`、游戏版本、加载器和端。已有 Host 时用 `mcquery session` 核对 `directory`、`pid`、`mode` 和 `operations`。写入、启动、重载和玩家操作应指向获准使用的开发副本。

## 模组和启动故障

- 本地盘点用 `mcenv mods --issues`，看 `dependencyCheck.status`、`coverage` 和 `issues`。查依赖用 `--deps "$ID"`，查移除影响用 `--why "$ID" --tree`，比较实例用 `--diff "$OTHER" --top-level`。未知的版本规则保留原文，按目标加载器的实际报错判断。查远端项目和下载用 [mcget](../../../docs/mcget.md)。
- 启动失败先读 `diagnostic`。用 `mcenv diagnose --run-id "$RUN"` 查同一轮异常，缺上下文时加 `--source "$SOURCE" --full`。外部启动用 `--local` 并核对文件时间。保留首个异常、Caused by、文件和行号。引用日志前脱敏。详见 [mcenv](../../../docs/mcenv.md#获取本轮报错)。

## 追查配方和改动来源

1. 获取途径用 `mcquery server recipe --output "$ITEM"`，用途用 `--input "$ITEM"`。再按 `--id "$RECIPE" --details` 查原料、产物和覆盖范围。`relation: independent` 只说明两项分别命中，`preview` 只供展示。没有 Host 时标明当前注册情况未核实。
2. 需要枚举时用 `nextCursor` 续页，遇到 `stale_query` 丢弃旧页重查。核对页和行的 `partial`。从 `unresolved` 取原因，保留筛选条件，去掉详情和旧游标，用 `--unresolved "$REASON"` 查待判定的 ID 与实现类。查看器数据另列来源。见 [mcquery](../../../docs/mcquery.md#服务端配方)。
3. 用 `mcquery server resource --id "$RESOURCE"` 查生效来源，客户端资源改用 `client`。用 [mcrg](../../../docs/mcrg.md) 的 `--id` 定位声明，`--ref` 查显式引用，`mcrg -F -t script -C2 -e "$RECIPE" -e "$ITEM"` 追脚本。无结果时检查搜索范围、读取错误和嵌套归档。
4. 用 `mcjava class "$CLASS" mods --mixins --json` 查实现和 Mixin 声明。`skippedNested` 非零时按需限定 JAR 并加 `--nested`。涉及游戏类时先核对[版本和映射](../../../docs/mcjava.md#目标版本与映射)。把 `path` 和 `caller` 交给 [mcdecomp](../../../docs/mcdecomp.md)。运行时合并标记另用 `mcquery` 查。

## 修改与确认

- 先查当前引擎阶段提供的事件和成员。把候选传给 `mcdev check - --path "$RELATIVE_PATH"`，按 `diagnostics[].lookup` 继续查。退出码 3 时检查跳过项和警告。详见 [mcdev](../../../docs/mcdev.md)。
- 写入后按改动选择 `mcctl reload data`、`mcctl reload resources`、引擎重载或重启。重新获取引用，回读同一目标。需要观察事件时，动作前 `mcwatch mark`，动作后用同一 `stream` 和 `cursor` 读取，核对 `dropped`。标签差异用 [mcnbt](../../../docs/mcnbt.md)。

## 玩家操作与自绘界面

- 用 `mcplay observe` 定位目标，手持用 `stack`，控件用 `screen --limit 8`，物品槽和光标用 `menu`。查方块状态先看 `providers`，按需 `inspect`。仅用当前引用操作。已发送而结果不明时先读回现场，避免重复点击。
- 先按 `kind`、`text` 缩小范围。确实缺少视觉信息时只截一张。跨调用传 `--since-frame` 或 `--since`，遇到 `skipped`、`unchanged` 时跳过。参见 [mcplay](../../../docs/mcplay.md#截图去重)。
- 等待时设定完成条件和超时。获准[加速](../../../docs/mcctl.md#持续加速)时记录作用范围与 `lease`，结束时恢复。重复流程用 [SDK](../../../docs/sdk.md) 组合，只回传关键变化。
- 同一类数据反复缺失时，在当前项目的 `.mcbench/plugins/` 编写[读取器](../../../docs/plugins.md)。从本次实例确定游戏、加载器、模组版本和端。只在可信副本用 `--bench --plugins` 启动。环境查询用 `plugin.query`，玩家观察用 `plugin.play`。执行 `mcctl reload plugins` 后检查 `completed`、`plugins.skipped` 和 `plugins.error`。
