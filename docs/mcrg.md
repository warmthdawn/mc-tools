# mcrg

```sh
export MC_PACK="/path/to/game"
mcrg -F -C2 -t script 'ae2:quartz_fiber'
mcrg --id create:crushing/gravel --field 'results/*/chance' --json --stats
mcrg --input minecraft:gravel --output minecraft:flint --recipe-type create:crushing
mcrg --id '#forge:ingots/copper'
mcrg --files -t lang -g '**/zh_cn.json'
mcrg --cat 'mods/demo.jar!/assets/demo/lang/zh_cn.json'
mcrg -t class -F 'bottomless/allow' mods
```

使用 PATH 里的 ripgrep 进行正文匹配。没有 MC_PACK 时从当前目录开始。路径可以是目录、普通文件、JAR、ZIP、mrpack、包内路径或标准输入 `-`。`--nested` 才会自动进入嵌套包。默认目录遍历跳过存档、日志、备份、库、常见账号文件和符号链接。要看已知文件可以指定完整路径。

`--id` 根据文件名找数据、函数、结构和资源，保留多个来源。`--field` 使用 JSON Pointer，支持单层 * 与多层 **。和 --id 一起用时，附加正文过滤请用 `-e PATTERN`。配方条件只匹配常见的直接声明槽位，不展开标签或执行脚本。类常量的 `cp[n]` 是常量池序号。

文本结果可用管道继续筛选，`--json` 每行一条命中，`--stats` 向 stderr 写统计。退出码 0 命中，1 在指定范围内没有命中，2 读取不完整或参数无效。命中上限和读取问题分别保留为 limited 和 errors。单个文件最多读取 32 MiB，一次扫描总计 1 GiB。
