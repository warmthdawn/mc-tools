# mcrg

```sh
export MC_PACK="/path/to/game"
mcrg -F -C2 -t script 'ae2:quartz_fiber'
mcrg --id minecraft:bread --field result --field 'results/*' --json
mcrg --id create:crushing/gravel --field 'results/*/chance' --json --stats
mcrg --ref minecraft:iron_ingot -t recipe --nested --json --stats
mcrg --input minecraft:gravel --output minecraft:flint --recipe-type create:crushing
mcrg --id '#forge:ingots/copper'
mcrg --files -t lang -g '**/zh_cn.json'
mcrg --cat 'mods/demo.jar!/assets/demo/lang/zh_cn.json'
mcrg -t class -F 'bottomless/allow' mods
```

使用 PATH 里的 ripgrep 进行正文匹配。没有 MC_PACK 时从当前目录开始。路径可以是目录、普通文件、JAR、ZIP、mrpack、包内路径或标准输入 `-`。`--nested` 才会自动进入嵌套包。指定的起点不继承上层目录的忽略规则，起点内的忽略规则仍生效。默认目录遍历跳过存档、日志、备份、库、常见账号文件和符号链接。要看已知文件可以指定完整路径。

`--id` 根据文件名找数据、函数、结构和资源，保留多个来源。`--field` 使用 JSON Pointer，支持单层 * 与多层 **。重复传入 --field 可一次提取多种结构，最多 32 个不同字段。命中按文档顺序返回，同一位置只返回一次。SDK 的 field 接受字符串或数组。和 --id 一起用时，附加正文过滤请用 `-e PATTERN`。类常量的 `cp[n]` 是常量池序号。

文本结果可用管道继续筛选，`--json` 每行一条命中，`--stats` 向 stderr 写统计。退出码 0 命中，1 在指定范围内没有命中，2 参数无效、读取不完整或配方引用的用途待查。命中上限和读取问题分别保留为 limited 和 errors。单个文件最多读取 32 MiB，一次扫描总计 1 GiB。

## 从引用找用途

```sh
mcrg --ref minecraft:iron_ingot -t recipe --nested --stats
mcrg --ref minecraft:iron_ingot -t recipe --nested -e ' unknown$' --json
mcrg --ref forge:ingots/iron --ref '#forge:ingots/iron' -t recipe --ids
mcrg --input minecraft:netherite_ingot --recipe-type minecraft:smithing_transform --stats
mcrg --id minecraft:netherite_axe_smithing -t recipe --ref '*' --json
```

- **先找位置。** `--ref` 遍历选定的 JSON、JSONL、NDJSON 和 mcmeta，精确比较解码后的键名和字符串值。可重复传多个 ID，命中任一个即返回。只知道文件 ID 时，结合 `--id` 和 `--ref '*'` 列出文档里的所有完整 ID。无需预先知道模组、字段名或嵌套层级。默认不限制目录结构，可用 `-t recipe` 限定配方。每处返回 path、location 和 record。record.part 区分 key 与 value，record.ref 保留原值。JSON Pointer 的 / 和 ~ 分别转为 ~1 和 ~0。
- **再看用途。** 位于配方路径时附加配方 id 和 role。input、output 表示直接槽位线索，type 表示顶层序列化器，unknown 表示用途待查。改变角色规则不会改变 `--ref` 的命中集合。示例第二行只取未知位置。限定序列化器可用 `--recipe-type`。只需要文件 ID 时用 `--ids`，这会把范围缩小到能从路径取得资源 ID 的文件。
- **筛选直接声明。** `--input`、`--output` 和 `--recipe-type` 同时给出时要求同一文档满足全部条件。输出只含相应槽位的声明，保留原字段、位置、数量和概率。仅凭出现位置不能确定用途的引用不计入槽位、ID 或分组。统计中的 unresolved 是含待查引用的文档数，examples 至多列出三个样本。要看所有引用，改用 `--ref`。同一份文档可以既有直接槽位又有其他用途待查的引用。
- **解释空结果。** scanComplete 只反映是否读完指定范围。待查引用会使槽位筛选 complete 为 false 并返回 2，哪怕 errors 为 0。重复键、无效 JSON、非 UTF-8 或超出读取上限会报告错误。默认略过嵌套包，统计中的 nested 记录跳过数。加 `--nested` 最多进入四层归档，超过会报读取不完整。

范围只含写出的完整 ID。标签在 `--ref` 中按原文匹配，例如 `{"tag":"forge:ingots/iron"}` 用不含 # 的 ID。筛选原料标签用 `--input '#forge:ingots/iron'`。字符串中的片段和脚本正文用 `mcrg -F`。省略命名空间、间接标签成员、拼接或动态生成的 ID 均不能据静态零结果排除。用 [mcquery](mcquery.md) 查已加载的注册表和配方，再按任务核对实际行为。

## 降低结果体积

```sh
mcrg --input minecraft:iron_ingot --ids
mcrg --input minecraft:iron_ingot --group-by type --stats
mcrg --files -t recipe --group-by namespace
mcrg --group-by archive -t script -F 'minecraft:iron_ingot'
mcrg -f terms.txt --iglob '*.JS' -G '*test*' --count-matches --include-zero
mcrg -U --multiline-dotall -t script 'remove\(.{0,120}?output' -o
mcrg -d 2 --max-filesize 1M -t script --files-without-match 'event'
```

--ids 按源文件返回资源 ID，保留同名重复来源。配合 --json 可还原路径。只按名称列举时用 --ids -t recipe，附加正文模式用 -e。--group-by 每个命中文档计一次，type 按静态配方中的 type 分类，namespace 按资源命名空间分类，archive 按最外层归档分类。读不完整或提前停止时，JSON 汇总的 complete 为 false，脚本也可读取统计里的 errors 和 limited。

-f 的模式文件相对命令执行目录，一行一个模式。-f - 从标准输入读模式。-G 等同于取反路径规则。-d 分别用于文件系统目录与归档内部目录，--max-filesize 按文档解压后的字节数筛选。-c 计命中行，--count-matches 计非重叠匹配，--include-zero 保留零结果。-b 给出从文件起点计算的字节偏移，--trim 去掉结果行前导空白。

-U 在每份原始文本内跨行，--multiline-dotall 同时允许点号匹配换行。JSON 输出跨行命中带 endLine。批量多行检索使用私有临时目录和生成的数字文件名，每批完成后清理。字段、配方和常量按独立记录查找，不支持跨记录正则。
