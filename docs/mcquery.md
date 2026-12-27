# mcquery

[连接 Host](host.md#连接游戏) 后运行 `mcquery session`。在 `operations` 确认服务端查询是否可用。客户端还在标题页时，先进入单人世界。专服需要连接该服务器的 Host。

## 服务端配方

查询当前配方管理器，能看到脚本已经添加、替换或移除配方后的状态。

```sh
mcquery server recipe --output minecraft:bread --limit 5
mcquery server recipe --input minecraft:wheat --limit 5
mcquery server recipe --id minecraft:bread --details
```

先按产物或原料查 ID，再用结果中的 ID 展开详情。`--id` 精确匹配，`--text` 搜 ID 片段。需要进一步筛选时可组合以下条件。

| 在 `mcquery server recipe` 后追加 | 查什么 |
| --- | --- |
| `--input '#minecraft:planks' --output minecraft:stick` | 同一配方中有木板标签成员和木棍产物。标签参数要加引号 |
| `--type minecraft:crafting --serializer minecraft:crafting_shaped` | 同时限定运行时配方类型和序列化器 |
| `--input minecraft:diamond_sword --type minecraft:smithing --details` | 在锻造配方中查钻石剑对应的槽位 |
| `--input fluid:minecraft:water` | 查用水的配方。流体产物改用 `--output fluid:…`，需相应读取器 |

### 读懂一条结果

- `matchedInput` 给出第一个命中槽位及依据。`Ingredient.getItems` 来自公开候选，`Ingredient.test` 表示普通物品栈通过原料判断。以标签反查时，命中成员并不能确定原文件写了该标签。
- `--details` 展开 `ingredients`、`fluidInputs`、`outputs` 和 `fluids`。有序合成按 `width` 和 `height` 逐行读，保留 `empty` 空格。同一槽内的 `choices` 是备选项。每槽最多显示 32 项，`total: null` 表示未穷举。锻造的 `role` 区分模板、基底和添加物。
- 查产物时看 `matchedOutput`。`outputCoverage.items` 为 `primary` 时只读到了主展示栈，可能遗漏副产物。`reader` 表示扩展提供了数据，流体覆盖情况另看 `outputCoverage.fluids`。带附加数据的栈看 `snbt` 和 `nbtOmitted`。
- 同时筛选输入和产物时，`relation` 的 `single` 表示单一产物，`base` 表示产物取决于基底，`independent` 只表示两个条件分别命中。`preview` 只供展示。查询不执行合成，概率和机器条件要用 [mcplay](mcplay.md) 检查实际结果。

### 续页与未判定项

服务端配方使用 `nextCursor`。将它赋给 `CURSOR`，保留原来的筛选条件和详情开关，仅可调整 `--limit`。

```sh
mcquery server recipe --input minecraft:wheat --limit 5 --cursor "$CURSOR"
```

1. 即使当前页的 `rows` 为空，也要读到 `nextCursor` 为空。遇到 `stale_query` 时丢弃旧页，从头查询。重载数据后也应重新查询。
2. 检查页和每条记录的 `partial`。需要找出未判定的配方时，从 `unresolved` 取原因，去掉 `--details` 和旧游标，保留原筛选条件重新查。返回的 ID 和实现类用于排查，单独统计。
3. 其他按偏移分页的列表取 `nextOffset` 传给 `--offset`。服务端配方不能用偏移替代游标。

```sh
mcquery server recipe --input minecraft:wheat --unresolved opaque_ingredients
```

| 原因 | 下一步 |
| --- | --- |
| `opaque_ingredients`、`opaque_output` | 按 ID 查详情，检查 `implementation` 和可用的 `recipeReaders` |
| `primary_only` | 需要核实副产物时，查对应模组的读取器或查看器 |
| `no_fluid_input_reader`、`no_fluid_reader` | 检查是否安装了能读该配方的[扩展](host.md#forge-1201-通用扩展)或[项目插件](plugins.md) |
| `incomplete_fluid_inputs`、`incomplete_outputs` | 查看明细中被截断或读取失败的项 |
| `type_unavailable`、`serializer_unavailable` | 核实对应注册表和加载日志，检查该行的 `typeError` 或 `serializerError` |

### 查看器中的配方

若 `mcquery session` 的 `recipeViewers` 列出对应查看器，可用 `mcquery jei recipe --output minecraft:bread` 或 `mcquery emi recipe --input minecraft:wheat` 查询客户端索引。查看器的展示 ID 可能与服务端配方 ID 不同。

## 注册表、标签和资源

| 目标 | 命令 |
| --- | --- |
| 已加载的模组版本 | `mcquery server mods --id minecraft` |
| 查注册表与条目 | `mcquery server registry --text entity`、`mcquery server entry --registry minecraft:entity_type --id minecraft:zombie` |
| 列出标签成员 | `mcquery server item --tag minecraft:planks` |
| 反查物品所属标签 | `mcquery server tag --registry item --entry minecraft:oak_planks` |
| 检查标签是否存在 | `mcquery server tag --registry item --id minecraft:planks` |
| 已选数据包与函数 | `mcquery server packs`、`mcquery server functions --text load` |
| 查看命令参数结构 | `mcquery server command --text "give "` |
| 查客户端资源与按键 | `mcquery client resource --id minecraft:models/item/iron_ingot.json`、`mcquery client bindings --text inventory` |
| 查物品的默认栈 | `mcquery client item --id minecraft:iron_ingot`。查玩家实际手持用 `mcplay stack --hand main` |

标签出现 `conflicts` 时，`listed` 表示标签列表包含该物品，`bound` 表示物品持有该标签。等重载结束后复查。

要定位生效的文件，先查 `resource`。1.20.1 用 `minecraft:recipes/bread.json`，1.21.1 用 `minecraft:recipe/bread.json`。

```sh
mcquery server resource --id minecraft:recipes/bread.json --content
```

`selected` 是选中的来源，`stack` 保留各来源顺序。`--content` 读取最多 256 KiB 的完整 UTF-8 文本，失败时看 `skipped`。若内容和配方查询不一致，用 [mcrg](mcrg.md) 追查覆盖文件和脚本。

## 从用途查到可调用的脚本接口

在 `mcquery session` 的 `scripts` 中确认引擎、主题和阶段。缺少引擎时按[扩展要求](host.md#forge-1201-通用扩展)安装模组和适配器，再重启。

```sh
mcquery kubejs events --stage server --text recipe
mcquery kubejs members --of ServerEvents.recipes --id remove
mcquery kubejs members --of ServerEvents.recipes/custom --text id
mcquery kubejs recipe --text crafting
mcquery kubejs scripts --stage startup
```

KubeJS 的 `--stage` 可选 `server`、`client` 和 `startup`。从 `id` 或 `membersOf` 继续查成员，沿 `/方法名` 或 `/字段名` 最多追踪五层。`kubejs recipe` 查构造器和字段。`mode: json` 表示可以传 JSON 对象。检查候选脚本用 [mcdev](mcdev.md)。

```sh
mcquery crt loaders
mcquery crt brackets
mcquery crt classes --text IItemStack
mcquery crt members --of crafttweaker.api.item.IItemStack --id amount
```

CraftTweaker 的 `--stage` 对应 loader，默认 `crafttweaker`。精确名称查不到时看 `suggestions`，或改用 `--text` 搜索。

## 已加载实现的 Mixin 来源

在 `server entry`、`item`、`block`、`fluid` 或 `recipe` 上加 `--mixins`。例如 `mcquery server item --id minecraft:iron_ingot --mixins`。`mixedBy` 来自实现类方法保留的 `MixinMerged` 标记，`mixinsPartial` 表示读取不完整。要查注解声明、父类或来源 JAR，用 [mcjava](mcjava.md)。
