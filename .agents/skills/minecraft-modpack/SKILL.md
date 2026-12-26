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

- **本地依赖**　用 `mcenv mods --id "$ID" --details`，向下查 `--deps "$ID"`，排查移除影响用 `--why "$ID" --tree`。两包对比先用 `--diff "$OTHER" --top-level`，再按 ID 看内嵌来源。读 `--issues` 的 dependencyCheck、coverage 和 issues。unknown 需要查证，别据此补装。远端发布页、版本、下载才用 [mcget](../../../docs/mcget.md)。
- **配方为何消失**　先用 `mcrg --ref "$ITEM" -t recipe --nested --json --stats` 查所有显式引用。按 path 和 location 看上下文，保留 role 为 unknown 的线索。只找直接产物时用 `--output "$ITEM" --ids --stats`，有 unresolved 时用 `--ref "$ITEM" -t recipe -e ' unknown$'` 回查。已知配方 ID 时用 `--id "$RECIPE" -t recipe --ref '*'` 列出其中的完整 ID。陌生结构用 --cat 取对应文件。再用 `mcrg -F -t script -C2 -e "$RECIPE" -e "$ITEM"` 同查按 ID 删除和按产物替换。必要时检查标签、统一替换规则及脚本生成的 ID。对照 `mcquery server recipe --output "$ITEM"` 和单个 `--id "$RECIPE" --details` 的 outputs、fluids、outputCoverage 与 partial。遇到 primary_only 时，只能确认查过主产物，不能排除副产物。查看器索引、原始文件、服务端成品分别说明。
- **资源和代码来源**　先用 [mcrg](../../../docs/mcrg.md) 的 --field、--group-by 和 --cat 缩小范围。查加载顺序用 `mcquery server resource --id "$RESOURCE"`，客户端资源改用 client，必要时加 --content 读取胜出文件。查类用 `mcjava class "$CLASS" mods --game --mixins --json`。skippedNested 非零时按需限定 JAR 并加 --nested。mixedBy 的 declared 只表明注解目标，运行时 --mixins 也只覆盖可观察到的合并方法。定位到方法后才用 mcdecomp。
- **启动失败**　先读 mcenv 返回的 diagnostic。用 `mcenv diagnose --run-id "$RUN"` 取同次异常链，缺上下文时按 source 取 --full。外部启动用 --local，核对文件时间。保留异常、Caused by、相关文件和行号，分清首个错误与退出时的连带异常。只引用脱敏内容。

## 修改和确认

1. 从 [mcquery](../../../docs/mcquery.md) 查目标阶段支持的事件、签名与注册表。把候选交给 `mcdev check - --path "$RELATIVE_PATH"`，磁盘文件可用 --pack 指定根。按 diagnostics 中的 lookup 缩小查询。partial、unsupported 和 skipped 说明哪些检查尚未覆盖。
2. 用编辑器做最小修改。数据包用 `mcctl reload data`，资源包用 `mcctl reload resources`。脚本按引擎的实际阶段选择重载或重启。检查返回值，再查一次修改目标。
3. 涉及玩家时用 `mcplay stack --hand main --nbt`、observe 或 inspect 读取现场。动作前 `mcwatch mark`，之后按同一 stream 和 cursor 读取，用 --where 限制事件的 ID、坐标或物品，检查 dropped，最后回读状态。大段标签用 [mcnbt](../../../docs/mcnbt.md) 比较。需要反复做时按 [SDK 示例](../../../docs/sdk.md) 组合脚本，只返回差异和必要证据。

报告结论时注明实例、证据来源、关键路径或 ID、未覆盖范围。静态搜索无命中时先核对范围、退出码、错误和分页。不要把未运行的步骤写成已验证。
