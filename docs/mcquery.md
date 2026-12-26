# mcquery

查询 Host 实际加载的环境。用 `--session DIR` 或 MCBENCH_DIR 指定会话。所有命令默认返回 JSON。查某个主题的可选项可运行 `mcquery server item --help`。

```sh
mcquery session
mcquery server mods --text create
mcquery server item --id minecraft:iron_ingot --mixins
mcquery server registry --text biome
mcquery server entry --registry minecraft:entity_type --id minecraft:zombie
mcquery server item --tag forge:ingots/iron
mcquery server tag --registry item --entry minecraft:iron_ingot
mcquery server recipe --input minecraft:iron_ingot --type minecraft:crafting
mcquery server recipe --input '#forge:ingots/iron' --output minecraft:iron_block
mcquery server recipe --serializer minecraft:crafting_shaped --limit 3
mcquery server recipe --id minecraft:bread --details
mcquery server recipe --id create:crushing/gravel --details
mcquery server functions --text load
mcquery server command --text "give "
mcquery server packs
mcquery server resource --id minecraft:recipes/bread.json --content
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

查询 server 或 client 的 resource 时，加 --content 读取胜出的 UTF-8 文本。至多读取 256 KiB 的完整内容，附原始字节数和 SHA-256。超限、二进制或读取失败时返回 partial 与 skipped，保留来源信息。这里看到的是资源管理器选中的文件。脚本可能进一步替换配方，应另查 server recipe 确认最终结果。

### 当前会话的能力

mcquery session 列出 operations 和已注册的 scripts、recipeReaders、recipeViewers。脚本的 topics、defaultStage、stages 来自扩展自身。主菜单和已进入世界时的可用操作可能不同，实际可用范围以 operations 为准。真实 Host 还报告 directory、pid 和 hostReload。把目录和进程号与 mcenv session 返回值对照，避免误连另一份实例。hostReload 只计经 Host 完成并确认的重载。

对于清单外的新扩展，可直接使用 mcquery 引擎名 主题名，或用 SDK 的 host.query.script(engine, topic, options)、host.query.viewer(name, options)。客户端会先确认 Host 注册了该能力。只有脚本和查看器的查询会经过这条路径。

### 服务端配方

server recipe 支持 --type 配方类型、--serializer 序列化器、--input 物品或 #标签、--output 物品或 fluid:命名空间:路径，可组合。标签按已加载原料候选的成员关系判断，不能据此推断原始文件使用了哪个标签。查询仅读配方公开的候选和产物，不尝试合成、投掷概率或访问当前玩家。view 为 advertised。动态配方、缺少流体读取器或候选过多时检查 partial、skipped 和 unresolved。没有命中只适用于已读到的公开信息。

筛选时 offsetMode 为 recipeIds，nextOffset 指向下一个待检查的配方索引。Host 每批最多访问 2048 个配方，CLI 与 SDK 自动衔接最多 64 批，读到 limit 即返回。空页也请检查 nextOffset。查询期间若发生数据重载，应从头重查。--details 配合单个 --id 读取完整候选、产物、数量和可用的概率。type 和 serializer 分开返回。

配方详情和产物命中行的 `outputCoverage` 分开描述物品和流体。items 为 primary 表示只读到通用主产物，reader 表示有读取器报告物品，none 表示没有可用的公开物品结果。fluids 为 reader 或 none。outputSources 给出实际来源。读取器只补充流体或额外产物时，通用主产物仍然保留。主产物读取失败会标记 partial 并在详情中记录 primaryError，其余读取器继续尝试。

只读到主产物时，匹配它可以返回命中。查询其他物品时，不能据此排除副产物，返回 `partial=true`，`unresolved.primary_only` 记录这类配方数。流体无读取器时对应 no_fluid_reader。读到的物品和流体仍限于配方公开的数据，reader 不代表验证了实际加工行为。一次查询可以同时有命中和待查项。

安装可选的 Create 扩展后，砂砾粉碎配方的 outputs 会包含沙子、燧石和黏土球。extensions.create 提供该扩展的 duration 和 heat 等额外信息。SDK 可直接读取 row.outputs，无须根据具体模组名分支。

### 标签方向

| 已知 | 目标 | 命令 |
| --- | --- | --- |
| 标签 ID | 列出物品成员 | mcquery server item --tag demo:test |
| 物品 ID | 找出它所属的标签 | mcquery server tag --registry item --entry minecraft:quartz |
| 标签 ID | 确认标签是否存在 | mcquery server tag --registry item --id demo:test |

刚卸载数据包时，已命名标签的成员列表和单个物品上的绑定可能暂时不一致。查询列表时会核对本页物品，反向查询可加 --id 指定一个标签来核对。若结果包含 conflicts，listed 表示物品仍在标签列表内，bound 表示物品持有该标签。此时 partial 为 true，建议确认重载已完成并复查。

## 从用途查到可调用的脚本接口

在测试实例显式安装匹配的 kubejs 或 crt 扩展，见 [Host 构建](host.md)。Agent 可以从前一步的 id 或 membersOf 继续查。完整 Forge Host 缺少对应的脚本适配器时返回 script_adapter_unavailable。仅提供部分操作的测试 Host 返回 unsupported。先用 mcquery session 查看当前 operations。没有全局声明文件、编辑器服务或 ProbeJS 运行依赖。设计参考了 [ProbeJS](https://github.com/Prunoideae/ProbeJS) 和 [KubeJS 文档](https://kubejs.com/wiki/addons/probejs) 对类型和资源信息的组织。

```sh
mcquery kubejs events --stage server --text recipe
mcquery kubejs events --id ServerEvents.recipes
mcquery kubejs members --of ServerEvents.recipes --id remove
mcquery kubejs members --of ServerEvents.recipes/custom --text id
mcquery kubejs globals --id Item
mcquery kubejs members --of Item --id of
mcquery kubejs recipe --text mixing
mcquery kubejs recipe --id create:mixing
mcquery kubejs scripts --stage startup
```

- --stage 可选 server、client、startup，默认 server。事件名称连接到回调参数的可见成员。全局绑定只读取名字或对象类型。沿着 /method 或 /field 可查返回类型的下一级，最多 5 跳。方法签名由当前 Rhino 暴露的成员得出，保留重载、脚本别名、声明类和 Java 名，便于再用 mcjava 定位。动态属性和运行时参数转换可能无法展开。
- kubejs recipe 读取 KubeJS 配方类型的构造器、参数顺序、字段及其输入输出角色。与 server recipe 查询已加载的配方实例分开。实际配方类型取决于当前整合包的附属模组。mode 为 json 表示通用 JSON 接口，不能从空的 fields 推断配方不需要原料。缺少单参数构造器时，KubeJS 允许传入一个对象，这个分支在 overloads 中标为 kind 为 json。
- --text 用于找名字。--id 用于展开一个名字。精确查询落空时仍保留空 rows，suggestions 最多列出三个在当前范围中出现的相近 ID。例如 `mcquery kubejs members --of ServerEvents.recipes --id remvoe` 可以得到 `remove`。候选文件的检查交给 mcdev check。

```sh
mcquery crt loaders
mcquery crt brackets
mcquery crt globals
mcquery crt classes --text IItemStack
mcquery crt members --of crafttweaker.api.item.IItemStack --id amount
```

CraftTweaker 的 stage 对应 loader，默认 crafttweaker。类与扩展从目标环境的 ZenClassRegistry 读取，成员按 ZenCode 注解展示。

## 已加载实现的 Mixin 来源

在 server entry、item、block、fluid 和 recipe 上加 --mixins。mixedBy 取自查询结果里 implementation 类自身的方法标记，mixinEvidence 为 runtime.MixinMerged。仅读目标已加载实现，不接受任意类名。最多列 64 个来源，反射受限或超过上限时返回 mixinsPartial。空数组表示没观察到该标记，不能排除父类的注入、其他转换或未保留标记的 Mixin。静态目标和 JAR 来源用 [mcjava](mcjava.md) 查。
