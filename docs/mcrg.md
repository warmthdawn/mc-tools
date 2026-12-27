# mcrg

搜索脚本、配置、翻译和归档内的声明。要查当前能合成什么，先用 [mcquery server recipe](mcquery.md#服务端配方) 拿到配方和物品 ID，再用 mcrg 追查编辑位置。

## 选择搜索方式

| 已知线索 | 命令 |
| --- | --- |
| 脚本里的原文 | `mcrg -F -t script -C2 'minecraft:iron_ingot'` |
| 多个关键词 | `mcrg -F -t script -e minecraft:bread -e minecraft:wheat` |
| 配置项的正则 | `mcrg -t config -i -C2 'blacklist\|whitelist'` |
| 中文翻译 | `mcrg -t lang -g '**/zh_cn.json' --field '**' '铁锭'` |
| 标签文件 | `mcrg --id '#minecraft:planks'` |
| 模型中的贴图字段 | `mcrg -t model --field 'textures/*' 'block/iron'` |
| 类文件的 UTF-8 常量 | `mcrg -t class -F 'iron_ingot' mods`，查方法和调用点用 [mcjava](mcjava.md) |

相对路径以 `--pack`、`MC_PACK` 或当前目录为根。可传目录、文件、JAR、ZIP、mrpack、归档内路径或标准输入 `-`。默认跳过存档、日志、备份、库、常见账号文件和符号链接。需要主动进入嵌套归档时加 `--nested`，最多四层。

```sh
mcrg --files -t lang -g '**/zh_cn.json'
mcrg --cat 'mods/example.jar!/assets/example/lang/zh_cn.json'
```

第二行的路径替换为第一行返回的实际路径。也可直接读取 `外层.jar!/内层.jar!/路径`。

## 定位显式引用

```sh
mcrg --ref minecraft:iron_ingot -t loot --nested --json --stats
mcrg --ref minecraft:iron_ingot --ref minecraft:gold_ingot -t tag --ids
mcrg --id minecraft:chests/simple_dungeon -t loot --ref '*' --json
```

- `--id` 按文件路径找数据和资源，保留同一 ID 的多个来源。已知 ID 时，用 `--ref '*'` 列出文档里的全部完整 ID。
- `--ref` 精确匹配 JSON、JSONL、NDJSON 和 mcmeta 解码后的键和字符串值。重复传入表示任意一个命中。按原值写标签，例如 `{"tag":"minecraft:planks"}` 用 `--ref minecraft:planks`。只知道片段时用 `-F`。
- 结果的 `path` 是来源，`location` 是 JSON Pointer，`record.part` 区分键和值。键名中的 `/` 和 `~` 分别写成 `~1` 和 `~0`。`--field` 支持单层 `*` 和多层 `**`，最多 32 个不同字段。配合 `--id` 过滤内容时用 `-e` 指定模式。

## 控制返回量

```sh
mcrg --files -t loot --group-by namespace
mcrg -t script -F 'minecraft:iron_ingot' --group-by archive
mcrg -U --multiline-dotall -t script 'remove\(.{0,120}?output' -o
mcrg -d 2 --max-filesize 1M -t script --files-without-match 'event'
```

| 选项 | 作用 |
| --- | --- |
| `-l`、`--ids` | 只列文件或资源 ID。同名文件会保留多个来源 |
| `--group-by namespace`、`archive`、`type` | 分别按命名空间、最外层归档或配方类型汇总。每个文档只计一次 |
| `-m N`、`--limit N` | 每个文件或整个查询的命中上限 |
| `-c`、`--count-matches` | 计命中行数或非重叠匹配次数。加 `--include-zero` 保留零结果 |
| `-f FILE` | 相对执行目录读取模式，一行一个。`-f -` 从标准输入读 |
| `-g`、`--iglob`、`-G` | 筛选路径、忽略路径大小写、排除路径 |
| `-U`、`--multiline-dotall` | 跨行匹配和允许点号匹配换行。字段、配方和类常量按独立记录匹配 |
| `--json --stats` | stdout 每行一条 JSON，stderr 输出统计 |

## 离线核对配方声明

```sh
mcrg --id minecraft:bread -t recipe --ref '*' --json
mcrg --ref minecraft:wheat -t recipe --nested -e ' unknown$' --json
mcrg --input minecraft:wheat --recipe-type minecraft:crafting_shaped --stats
```

`--ref` 在配方路径下附带 `role`。`input`、`output` 表示直接槽位，`type` 表示顶层序列化器，`unknown` 表示用途待查。第二行只取用途待查的引用。

`--input`、`--output` 和 `--recipe-type` 要求同一文档满足全部条件。不能确定槽位的引用不计入命中，仍计入 `unresolved`。这时 `scanComplete` 可以为 true，而 `complete` 仍为 false。要看所有位置请用 `--ref`。

退出码 0 为命中，1 为选定范围内未命中，2 为参数错误、读取不完整或槽位筛选有未判定项。先看 `errors`、`limited`、`nested` 和 `unresolved`。单文件上限 32 MiB，一次扫描总计 1 GiB。
