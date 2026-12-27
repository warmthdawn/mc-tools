---
name: minecraft-modpack
description: 用 mc-tools 为 Minecraft 整合包定位本地模组与依赖、查找和修改配方、脚本、资源与数据包、追踪 Mixin 或排查启动和运行故障。适用于需要区分文件声明、实际加载结果与玩家现场的任务，也可用于编写 JS 或 TS 检查脚本。
---

# 整合包开发

先确认用户想改变或解释的可观察结果。只走能回答这个问题的步骤。能从文件确定时无需启动游戏。涉及写入或执行时确认目标是用户指定的开发目录。

## 锁定目标

从 mc-tools 根目录把 `$PWD/bin` 加入 PATH。将 MC_PACK 指向实例根目录，MC_HOME 指向共享 .minecraft。缓存放在实例外。先跑 `mcenv inspect`，核对游戏版本、加载器和端。没有实例时先查项目里的启动配置和清单，避免猜测。

已有 Host 时用 `mcquery session` 核对 directory、pid、operations 和 scripts。重载后重新取引用，跨页核对 hostReload。只在当前 Host 确认支持时调用具体引擎或查看器。

## 按问题选择证据

- **本地依赖**　用 `mcenv mods --id "$ID" --details`，向下查 `--deps "$ID"`，排查移除影响用 `--why "$ID" --tree`。两包对比先用 `--diff "$OTHER" --top-level`，再按 ID 看内嵌来源。读 `--issues` 的 dependencyCheck、coverage 和 issues。unknown 保留为提示，别据此补装或推断启动失败。验证兼容性时在可信副本实际启动，按 runId 读本轮诊断，并查询 Host 已加载的内容。--check 只试运行 JVM 参数。远端发布页、版本、下载才用 [mcget](../../../docs/mcget.md)。
- **获取途径和用途**　先查目标 Host 的 `mcquery server recipe --output "$ITEM" --details` 或 `mcquery server recipe --input "$ITEM"`。已知配方用 `--id "$RECIPE" --details`。物品标签用 `--input '#namespace:path'`，流体用 `fluid:namespace:path`。查看 matchedInput、outputs、fluidInputs、fluids 与 outputCoverage。组合查询中 independent 只表示原料与产物分别命中，base 表示取决于基底，preview 只供展示。比较有序配方时检查宽高和空槽，带 hasNbt 的栈按详情中的 snbt 核实。没有 Host 时声明尚未核实运行时，不能用磁盘命中数代替。
- **覆盖不足**　服务端配方保留筛选条件并传 --cursor "$NEXT_CURSOR"，读到 nextCursor 为空才算翻完。stale_query 时丢弃整轮旧页并从头重查。其他列表按 nextOffset 翻页。核对 partial、unresolved 和每行的 partial。保留原筛选条件，去掉 --details，追加 `--unresolved opaque_ingredients` 等实际返回的原因来取得待查 ID 和实现类。遇到 type_unavailable 时可按返回的 serializer 另查，再核对 ID。两个字段含义不同。primary_only 不能排除副产物。若有已就绪的查看器，用 `mcquery jei recipe` 或 `mcquery emi recipe` 补查，区分查看器的显示 ID 和服务端 ID。实际机器行为交给 mcplay 和 mcwatch 验证。
- **追查改动位置**　从运行时 ID 反查 `mcquery server resource --id "$RESOURCE" --content` 的胜出资源及来源。用 `mcrg --id "$RECIPE" -t recipe --nested` 定位源文件，`mcrg -F -t script -C2 -e "$RECIPE" -e "$ITEM"` 查删除和替换。需要核对文件直接写出的 ID 才用 --ref。动态注册可能没有源文件。查缺失配方时同时核对标签、脚本加载错误、重载和覆盖顺序。
- **资源和代码来源**　先用 [mcrg](../../../docs/mcrg.md) 的 --field、--group-by 和 --cat 缩小范围。查加载顺序用 `mcquery server resource --id "$RESOURCE"`，客户端资源改用 client，必要时加 --content 读取胜出文件。查类用 `mcjava class "$CLASS" mods --game --mixins --json`。skippedNested 非零时按需限定 JAR 并加 --nested。mixedBy 的 declared 只表明注解目标，运行时 --mixins 也只覆盖可观察到的合并方法。定位到方法后才用 mcdecomp。
- **启动失败**　先读 mcenv 返回的 diagnostic。用 `mcenv diagnose --run-id "$RUN"` 取同次异常链，缺上下文时按 source 取 --full。外部启动用 --local，核对文件时间。保留异常、Caused by、相关文件和行号，分清首个错误与退出时的连带异常。只引用脱敏内容。

## 玩家界面与等待

- 看 `mcquery session` 的 `screenReaders` 和 `recipeReaders`。先用 `mcplay screen --text 关键词 --limit 5`、`menu`、`hud` 或 `inspect` 查局部状态。任务用 `--kind quest`，储罐用 `--kind tank`，探矿仪用 `--kind deposit`。可见范围和读取器覆盖不完整时，不据此断言目标不存在。
- 槽位操作优先用 `slot`，保留回执里的新引用，只输出变化的槽位和目标状态。`sent: true` 或断线后先看背包与光标，不能盲目重发。重复遇到同一种自绘界面时，考虑扩展 [界面读取器](../../../docs/mcplay.md#控件和可选插件)。
- 结构化数据解答不了当前问题时才截一张图。批量操作只回传关键变化，不逐步读图，不批量展示历史截图。跨 CLI 调用传上一帧 `--since-frame` 或上一张图的 `--since`。遇到 `skipped` 或 `unchanged` 不再读图。只有需要观察未被读取器覆盖的自绘状态时才强制取新图。
- 测试副本等待机器加工时可用 [持续加速](../../../docs/mcctl.md#持续加速)，只加速一台机器用半径 0。脚本优先 `host.ctl.withSpeed`。用进度增量和服务端产物验证效果，设置超时，结束时恢复。

## 给当前项目补读取器

已有命令能给出可靠答案就直接用。遇到重复读图仍难辨认的 GUI、配方的未判定输入或机器内部状态，先查正在运行的实现类，再决定要补什么。只为当前包服务的适配写入整合包项目的 `.mcbench/plugins/`，不修改通用 Host 和扩展清单。

1. 查看 `mcquery session` 的 `plugins.directory` 和 `plugins.active`。没有插件环境时，只在可信开发副本下用 `--bench --plugins` 或 `--bench --plugins "$PROJECT/.mcbench/plugins"` 启动。脚本有游戏进程权限，先审阅目录里的代码。
2. 按[项目插件接口](../../../docs/plugins.md)写单个 JS。界面用 `plugin.screen`，机器用 `plugin.block`，配方用 `plugin.recipe` 并按实际类筛选。只读回调当前拿到的对象。未知结果返回 null，避免把未覆盖误报为空。无需构建、安装或把脚本放入游戏脚本引擎目录。
3. `mcctl reload plugins` 失败时旧读取器仍在工作，先查 `plugins.error`。成功后重新取引用，用一次命中、一次排除或可观察的状态变化复核。遇到 `reader_error` 查 `plugins.readerErrors`。只回传必要字段。
4. 只有需要改变内部执行逻辑时才用 `*.startup.js`。确认方法描述符和唯一匹配，遇到版本差异跳过。重新启动后检查 `plugins.startup`，再以进度和产物核实行为。开发插件随项目维护，发布时排除。

## 修改和确认

1. 从 [mcquery](../../../docs/mcquery.md) 查目标阶段支持的事件、签名与注册表。把候选交给 `mcdev check - --path "$RELATIVE_PATH"`，磁盘文件可用 --pack 指定根。按 diagnostics 中的 lookup 缩小查询。partial、unsupported 和 skipped 说明哪些检查尚未覆盖。
2. 用编辑器做最小修改。数据包用 `mcctl reload data`，资源包用 `mcctl reload resources`。脚本按引擎的实际阶段选择重载或重启。检查返回值，再查一次修改目标。
3. 涉及玩家时用 `mcplay stack --hand main --nbt`、observe 或 inspect 读取现场。动作前 `mcwatch mark`，之后按同一 stream 和 cursor 读取，用 --where 限制事件的 ID、坐标或物品，检查 dropped，最后回读状态。大段标签用 [mcnbt](../../../docs/mcnbt.md) 比较。需要反复做时按 [SDK 示例](../../../docs/sdk.md) 组合脚本，只返回差异和必要证据。

报告结论时注明实例、证据来源、关键路径或 ID、未覆盖范围。静态搜索无命中时先核对范围、退出码、错误和分页。不要把未运行的步骤写成已验证。
