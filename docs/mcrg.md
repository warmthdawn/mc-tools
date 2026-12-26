# mcrg

```sh
export MC_PACK="/path/to/game"
mcrg -F -C2 -t script 'ae2:quartz_fiber'
mcrg --id minecraft:bread --field result --field 'results/*' --json
mcrg --id create:crushing/gravel --field 'results/*/chance' --json --stats
mcrg --input minecraft:gravel --output minecraft:flint --recipe-type create:crushing
mcrg --id '#forge:ingots/copper'
mcrg --files -t lang -g '**/zh_cn.json'
mcrg --cat 'mods/demo.jar!/assets/demo/lang/zh_cn.json'
mcrg -t class -F 'bottomless/allow' mods
```

使用 PATH 里的 ripgrep 进行正文匹配。没有 MC_PACK 时从当前目录开始。路径可以是目录、普通文件、JAR、ZIP、mrpack、包内路径或标准输入 `-`。`--nested` 才会自动进入嵌套包。指定的起点不继承上层目录的忽略规则，起点内的忽略规则仍生效。默认目录遍历跳过存档、日志、备份、库、常见账号文件和符号链接。要看已知文件可以指定完整路径。

`--id` 根据文件名找数据、函数、结构和资源，保留多个来源。`--field` 使用 JSON Pointer，支持单层 * 与多层 **。重复传入 --field 可一次提取多种结构，最多 32 个不同字段。命中按文档顺序返回，同一位置只返回一次。SDK 的 field 接受字符串或数组。和 --id 一起用时，附加正文过滤请用 `-e PATTERN`。配方条件只匹配常见的直接声明槽位，不展开标签或执行脚本。类常量的 `cp[n]` 是常量池序号。

文本结果可用管道继续筛选，`--json` 每行一条命中，`--stats` 向 stderr 写统计。退出码 0 命中，1 在指定范围内没有命中，2 读取不完整或参数无效。命中上限和读取问题分别保留为 limited 和 errors。单个文件最多读取 32 MiB，一次扫描总计 1 GiB。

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
