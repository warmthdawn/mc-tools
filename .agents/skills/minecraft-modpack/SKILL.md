---
name: minecraft-modpack
description: 使用 mc-tools 开发和排查 Minecraft 整合包。用于核对依赖、追查配方和资源来源、定位 Java 与 Mixin 实现、修改脚本或数据包，以及验证运行结果和玩家操作。
---

# 整合包开发

按问题选择文件声明、运行时环境或玩家现场的证据。能从文件确定时无需启动游戏。写入或执行前核对目标开发目录。

通用技能只记录跨项目可复用的方法。具体模组、版本、ID、界面布局、操作流程和兼容条件从目标项目及本次会话取得。需要保留的项目知识写在该项目的说明或本地插件里。切换实例后重新确认。

## 锁定目标

使用源码目录时将 mc-tools 的 bin 加入 PATH。MC_PACK 指向实例根目录，MC_HOME 指向共享游戏目录，缓存放在实例外。用 `mcenv inspect` 核对游戏版本、加载器和端。没有实例时先查项目的启动配置和清单。

已有 Host 时用 `mcquery session` 核对 `directory`、`pid` 与 `mode`。从 `operations`、`scripts`、`recipeViewers`、`recipeReaders` 和 `screenReaders` 选择当前可用的能力。注册信息只说明可以尝试调用，覆盖范围以目标对象的实际返回为准。重载后重新取引用。

## 按问题选择证据

- **本地依赖**　用 `mcenv mods --id "$ID" --details`，向下查 `--deps "$ID"`，排查移除影响用 `--why "$ID" --tree`。两包对比先用 `--diff "$OTHER" --top-level`，再按 ID 看内嵌来源。读 `--issues` 的 dependencyCheck、coverage 和 issues。unknown 保留为提示，别据此补装或推断启动失败。验证兼容性时在可信副本实际启动，按 runId 读本轮诊断，并查询 Host 已加载的内容。--check 只试运行 JVM 参数。远端发布页、版本、下载才用 [mcget](../../../docs/mcget.md)。
- **获取途径和用途**　先查目标 Host 的 `mcquery server recipe --output "$ITEM" --details` 或 `mcquery server recipe --input "$ITEM"`。已知配方用 `--id "$RECIPE" --details`。物品标签用 `--input '#namespace:path'`，流体用 `fluid:namespace:path`。查看 matchedInput、outputs、fluidInputs、fluids 与 outputCoverage。组合查询中 independent 只表示原料与产物分别命中，base 表示取决于基底，preview 只供展示。比较有序配方时检查宽高和空槽，带 hasNbt 的栈按详情中的 snbt 核实。没有 Host 时声明尚未核实运行时，不能用磁盘命中数代替。
- **完整性**　要枚举服务端配方时，保留筛选条件并传 `--cursor "$NEXT_CURSOR"`，直到 nextCursor 为空。遇到 stale_query 或 hostReload 变化时丢弃旧页，从头重查。其他列表按各自返回的分页字段继续。核对结果和每行的 partial，即使翻完也可能有未判定项。
- **补查**　从 unresolved 选取实际返回的原因，保留筛选条件，去掉详情和旧游标，用 `--unresolved "$REASON"` 另查 ID 和实现类。仅有主要产物时仍可能有副产物。需要查看器证据时，从本次会话的 recipeViewers 选取名称，用 `mcquery "$VIEWER" recipe --output "$ITEM"` 补查。区分显示 ID 与服务端配方 ID。实际行为用 mcplay 和 mcwatch 核实。
- **追查改动位置**　用 `mcquery server resource --id "$RESOURCE"` 查实际加载来源，客户端资源改用 client。用 [mcrg](../../../docs/mcrg.md) 的 --id 定位声明，--ref 查显式引用，`mcrg -F -t script -C2 -e "$RECIPE" -e "$ITEM"` 追查脚本。动态注册可能没有对应文件。查缺失配方时核对标签、脚本报错、重载和覆盖顺序。
- **Java 和 Mixin**　用 `mcjava class "$CLASS" mods --mixins --json` 查模组实现。skippedNested 非零时按需限定 JAR 并加 --nested。涉及游戏类时核对[目标版本与映射](../../../docs/mcjava.md)，匹配时才加 --game。声明的注解目标和运行时可见的合并方法分别报告。确定方法后用 mcdecomp 读实现。
- **启动失败**　先读 mcenv 返回的 diagnostic。用 `mcenv diagnose --run-id "$RUN"` 取同次异常链，缺上下文时按 source 取 --full。外部启动用 --local，核对文件时间。保留异常、Caused by、相关文件和行号，分清首个错误与退出时的连带异常。只引用脱敏内容。

## 玩家界面与等待

- 界面先用 `mcplay screen --limit 8` 读一小页。看当前的 type、extensions、page 和 widgets。按实际返回的 kind 或可见文字用 `--kind "$KIND"`、`--text "$TEXT"` 缩小范围。page.more 为真时按需用 --offset 续页。空页、过滤无命中和读取失败分别处理。
- 按观察目标选择 `mcplay menu`、`hud`、`stack` 或 `inspect`。查方块状态时从 `mcplay providers` 选取已注册的读取器，核对 inspect 对该位置返回的状态。使用本次观察的引用执行操作，回读实际变化。已发送但结果未知时先核实现场，避免重复操作。
- 结构化数据不足时只截一张图。批量操作只回传关键变化。跨 CLI 调用传上一帧的 `--since-frame` 或上一张图的 `--since`，遇到 skipped 或 unchanged 就跳过。观察未被读取器覆盖的自绘变化时才强制取新图。
- 等待状态变化时先确定完成条件和超时。测试副本需要[持续加速](../../../docs/mcctl.md#持续加速)时，按影响范围选择全局或区域，脚本可用 `host.ctl.withSpeed`。用目标状态变化核实效果，结束时恢复。

## 给当前项目补读取器

已有命令能给出可靠答案就直接用。反复缺少同一类数据时，先定位当前对象的实现和可读取接口。仅为当前项目服务的适配放在项目的 `.mcbench/plugins/`，无需修改通用 Host 或扩展清单。

1. 查看 `mcquery session` 的 `plugins.directory` 和 `plugins.active`。没有插件环境时，只在可信开发副本下用 `--bench --plugins` 或 `--bench --plugins "$PROJECT/.mcbench/plugins"` 启动。标准 Node.js 模块具有本地执行权限，先审阅入口和依赖。
2. 在 `.mjs` 或 `.mts` 的首行声明实际适用的游戏、加载器、模组版本和端。按[项目插件接口](../../../docs/plugins.md)选择已有读取器。只选取必要字段，回调处理普通数据。无法用已有接口表达时，运行环境查询用 `plugin.query`，玩家现场用 `plugin.play`。按接口约定跳过不适用的对象，区分未知、部分可读和已确认为空。
3. `mcctl reload plugins` 失败时旧读取器仍在工作，先查 `plugins.error`。检查 `plugins.skipped` 的版本和重复适配提示。成功后重新取引用，用一次命中、一次排除或可观察的状态变化复核。遇到 `reader_error` 查 `plugins.readerErrors`。只回传必要字段。
4. 只有需要改变内部执行逻辑时才用 `*.startup.mjs`，通过 `--startup-plugins` 单独启用。确认方法描述符和唯一匹配，条件不符就跳过。若 `plugins.restartRequired` 为真，重启后检查 `plugins.startup`，再核实目标行为。开发插件随项目维护，发布时排除。

## 修改和确认

1. 从 [mcquery](../../../docs/mcquery.md) 查目标阶段支持的事件、签名与注册表。把候选交给 `mcdev check - --path "$RELATIVE_PATH"`，磁盘文件可用 --pack 指定根。按 diagnostics 中的 lookup 缩小查询。partial、unsupported 和 skipped 说明哪些检查尚未覆盖。
2. 用编辑器做最小修改。数据包用 `mcctl reload data`，资源包用 `mcctl reload resources`。脚本按引擎的实际阶段选择重载或重启。检查返回值，再查一次修改目标。
3. 需要事件证据时在动作前 `mcwatch mark`，之后用同一 stream 和 cursor 读取，按 --where 缩小范围，检查 dropped 并回读现场。大段标签用 [mcnbt](../../../docs/mcnbt.md) 比较。重复流程可用 [SDK](../../../docs/sdk.md) 组合，只返回差异和必要证据。

报告结论时注明实例、证据来源、关键路径或 ID、未覆盖范围。静态搜索无命中时先核对范围、退出码、错误和分页。不要把未运行的步骤写成已验证。
