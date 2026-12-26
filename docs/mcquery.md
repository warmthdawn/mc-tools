# mcquery

查询 Host 实际加载的环境。用 `--session DIR` 或 MCBENCH_DIR 指定会话。所有命令默认返回 JSON。查某个主题的可选项可运行 `mcquery server item --help`。

```sh
mcquery session
mcquery server mods --text create
mcquery server registry --text biome
mcquery server entry --registry minecraft:entity_type --id minecraft:zombie
mcquery server item --tag forge:ingots/iron
mcquery server tag --registry item --entry minecraft:iron_ingot
mcquery server recipe --id minecraft:bread --details
mcquery server functions --text load
mcquery server command --text "give "
mcquery server packs
mcquery server resource --id minecraft:recipes/bread.json
mcquery client resource --id minecraft:models/item/iron_ingot.json
mcquery client item --id minecraft:iron_ingot
mcquery client bindings --text inventory
mcquery jei recipe --output minecraft:bread
mcquery emi recipe --input fluid:minecraft:water
```

- `server` 从服务端读取已加载的注册表、标签、配方、函数、命令结构和数据包。命令只读已注册的参数结构。配方详情是配方公开的原料候选和声明结果，动态配方需要进一步观察。长列表按 `nextOffset` 继续读，`partial` 表示存在截断或无法展开的内容。
- `client` 读取客户端模组、资源包、已配置的按键绑定和按 ID 创建的默认物品样本。前述查询在主菜单也可使用。资源结果的 `selected` 标出胜出的来源，`stack` 保留资源管理器顺序。
- `jei`、`emi` 要求当前客户端安装对应扩展并加载查看器。空结果只对指定来源有效。输入与产物筛选使用查看器自己的索引。
- 手持物、槽位、当前画面、附近实体及实际方块都通过 `mcplay` 获取。读取文件中未加载的定义使用 `mcrg`。脚本与资源候选的检查使用 `mcdev`。
