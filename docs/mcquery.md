# mcquery

查当前配方、用途和获取途径，优先用 `mcquery server recipe` 读取 Host 连接的服务端。用 `--session DIR` 或 MCBENCH_DIR 指定会话。所有命令默认返回 JSON。查某个主题的可选项可运行 `mcquery server item --help`。

```sh
mcquery session
mcquery server mods --text create
mcquery server item --id minecraft:iron_ingot --mixins
mcquery server registry --text biome
mcquery server entry --registry minecraft:entity_type --id minecraft:zombie
mcquery server item --tag forge:ingots/iron
mcquery server tag --registry item --entry minecraft:iron_ingot
mcquery server recipe --output minecraft:stick --details
mcquery server recipe --input minecraft:oak_planks --limit 5
mcquery server recipe --input minecraft:netherite_ingot --type minecraft:smithing --details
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

- `server` 从服务端读取已加载的注册表、标签、配方、函数、命令结构和数据包。命令只读已注册的参数结构。配方详情是配方公开的原料候选和声明结果，动态配方需要进一步观察。服务端配方按 `nextCursor` 续页，其他长列表按 `nextOffset` 继续读，`partial` 表示存在截断或无法展开的内容。
- `client` 读取客户端模组、资源包、已配置的按键绑定和按 ID 创建的默认物品样本。前述查询在主菜单也可使用。资源结果的 `selected` 标出胜出的来源，`stack` 保留资源管理器顺序。
- `jei`、`emi` 要求当前客户端安装对应扩展并加载查看器。空结果只对指定来源有效。输入与产物筛选使用查看器自己的索引。
- 手持物、槽位、当前画面、附近实体及实际方块都通过 `mcplay` 获取。读取文件中未加载的定义使用 `mcrg`。脚本与资源候选的检查使用 `mcdev`。

查询 server 或 client 的 resource 时，加 --content 读取胜出的 UTF-8 文本。至多读取 256 KiB 的完整内容，附原始字节数和 SHA-256。超限、二进制或读取失败时返回 partial 与 skipped，保留来源信息。这里看到的是资源管理器选中的文件。脚本可能进一步替换配方，应另查 server recipe 确认最终结果。

### 当前会话的能力

mcquery session 列出 operations 和已注册的 scripts、recipeReaders、recipeViewers。脚本的 topics、defaultStage、stages 来自扩展自身。主菜单和已进入世界时的可用操作可能不同，实际可用范围以 operations 为准。真实 Host 还报告 directory、pid 和 hostReload。把目录和进程号与 mcenv session 返回值对照，避免误连另一份实例。hostReload 只计经 Host 完成并确认的重载。

启用[项目插件](plugins.md)时，session 还返回 `plugins`。用 `active` 查看每个脚本提供的读取器，用 `startup` 核对启动改动。项目配方读取器自动参与现有 `server recipe` 的查询。

对于清单外的新扩展，可直接使用 mcquery 引擎名 主题名，或用 SDK 的 host.query.script(engine, topic, options)、host.query.viewer(name, options)。客户端会先确认 Host 注册了该能力。只有脚本和查看器的查询会经过这条路径。

### 服务端配方

优先读 `ingredients`、`outputs`、`fluids` 和 `fluidInputs`。某些机器的标准预览 `result` 为空，但可选读取器能取得它们实际公开的列表。宿主统一负责标签解析、候选展开、筛选、分页和未判定项。扩展通过 `GameQueries.registerRecipeReader` 补充专有数据，可以在第三个回调中交回运行时的 `RecipeSlot` 列表。返回 null 表示该读取器不负责此类配方，空列表表示已知没有物品输入。多个读取器同时声明同一配方的输入会报告冲突。

例如，装有 GTCEu 的开发副本可用 `--extension gtceu` 读取能力列表及按刻消耗。它独立于配方查看器和加速兼容插件。下面的查询直接从服务端配方管理器找铜锭到青铜锭的途径。

```sh
mcquery server recipe --type gtceu:alloy_smelter --input minecraft:copper_ingot --output gtceu:bronze_ingot --details
```

同一槽的多个 `choices` 是可选项。按刻生效的槽标记 `perTick`，消耗概率为零的物品标记 `consumed: false`。随机数量按上下限描述，概率保留模组的 `chance`、`maxChance` 和 `tierChanceBoost`。配方声明的时长、EU/t 以及条件数在 `extensions.gtceu` 中。机器自身的速度、配方修正和条件仍可能影响运行结果。

直接读当前服务端的配方管理器，含脚本在其中新增、替换或移除配方后的状态。无需本地源文件、脚本框架或配方查看器。客户端需要进入已支持的世界，专服可以直接连接自己的 Host。没有 Host 时请先用 `mcenv session -C "$LAB"` 定位会话。查磁盘声明、脚本和配置用 [mcrg](mcrg.md)。

| 问题 | 在 `mcquery server recipe` 后追加 |
| --- | --- |
| 木棍有哪些获取途径 | `--output minecraft:stick --details` |
| 哪些配方可以用橡木木板 | `--input minecraft:oak_planks` |
| 钻石剑作为哪个槽位的原料 | `--input minecraft:diamond_sword --type minecraft:smithing --details` |
| 找到某个配方后核对当前状态 | `--id minecraft:netherite_sword_smithing --details` |
| 哪些配方用指定流体 | `--input fluid:create:chocolate`，需要能读取对应配方的流体原料 |
| 哪些配方的原料没有公开 | `--input minecraft:oak_planks --unresolved opaque_ingredients` |

**命中依据。** 可组合 --input、--output、--type、--serializer 和 --id 或 --text。--type 是运行时配方类型，--serializer 是序列化器。输入可以是物品、#物品标签或 fluid:命名空间:路径，输出可以是物品或流体。标签按当前物品成员判断，不能据此推断文件使用了哪个标签。

- matchedInput 给出第一个命中的候选、从零计数的槽位和依据。Ingredient.getItems 表示公开候选，Ingredient.test 表示原料判断接受了普通物品栈样本。SmithingRecipe 使用模板、基底和添加物各自的判断接口，role 分别为 template、base 和 addition。流体原料由读取器给出 ID、数量、槽位和来源。
- 按原料反查时返回可读的 result。若读取器提供多种产物，每个类别最多附四条，其余数量见 outputsOmitted 和 fluidsOmitted。按产物查时返回 matchedOutput。需要所有可读数据时加 --details，读取 ingredients、fluidInputs、outputs 和 fluids。数量与概率以实际读到的值为准。
- 有序配方详情给出 width 和 height，ingredients 从左到右、从上到下排列，empty 标识空格。带附加数据的栈标明 hasNbt，详情按配方共享 32 KiB 的 SNBT 预算。超限时返回 nbtOmitted 和 partial。
- 结果的 view 为 advertised。查询不执行合成、消耗物品或随机抽取。同时指定输入和产物时看 relation。single 表示标准实现的单一物品产物，base 表示来自基底的有条件产物，independent 表示同一配方中分别看到了原料和产物，不能推导二者一定发生转化。原版纹饰的静态预览只在详情的 preview 中出现，按实际基底判断可能的产物 ID 并标 conditional。对纹饰派生类或观察到 Mixin 合并标记的实现，仅保留预览和独立读取器证据，缺少产物证据时列为未判定。是否已镶嵌相同纹饰等执行条件仍需另查。物品 ID 检索不穷举 NBT、耐久和所有运行条件。查看器独有的展示配方与模组私有索引可能不在服务端管理器中。

**服务端配方续页**　保留筛选条件，传 `--cursor "$NEXT_CURSOR"` 或 SDK 的 `cursor:page.nextCursor`。只可改 limit。nextCursor 为空才算翻完。nextOffset 仅表示已访问的位置，单独传非零 offset 会报 recipe_cursor_required。游标校验管理器、已确认的重载、配方 ID 顺序和对象身份。若出现 stale_query，丢弃整轮结果并从头查。对象内部原地改字段、仅修改标签或外部状态，不保证能被身份比较发现。

**判断覆盖**　offsetMode 为 recipeIds，每批最多访问 2048 个 ID，CLI 与 SDK 自动衔接最多 64 批。列表默认 16 条，最多 128 条。批量详情默认 4 份，最多 16 份。每个原料槽展示前 32 个候选，total 为 null 表示未穷举。锻造详情最多检查 8192 种注册物品，按确切物品反查时直接判断该物品。发生重载时重新查询。

检查页和行的 partial。对未判定项，保留原筛选条件，移除 --details，传 `--unresolved 原因` 逐页查看相关 ID、实现类和原因。view 为 unresolved 的行用于排查，不计为肯定命中。常见原因如下。

| 原因 | 含义 |
| --- | --- |
| type_unavailable / serializer_unavailable | 指定的类型或序列化器无法读取或未注册，可保留对应筛选条件用 --unresolved 列出配方。未按该项筛选时仍可返回原料或产物命中，行内 typeError 或 serializerError 记录原因 |
| opaque_ingredients | 原料列表不可枚举，不能排除动态用途 |
| primary_only | 只读到主展示物品，无法排除未公开的副产物 |
| opaque_output | 缺少可用的公开物品产物 |
| no_fluid_input_reader / no_fluid_reader | 没有读取器提供流体原料或流体产物 |
| incomplete_fluid_inputs / incomplete_outputs | 部分数据截断或读取失败 |

outputCoverage 分开报告物品和流体。items 的 single 限于明确的原版单产物实现，包括有序、无序、熔炼、切石和锻造升级。base 表示纹饰基底规则，primary 表示只取得主展示栈，reader 表示有读取器，none 表示无相应数据。fluids 的 empty 表示该标准实现不提供流体产物。不会根据命名空间、JSON 字段或共享的序列化器给其他实现套用 single。多产物中还需检查概率。正向命中仍可能有部分信息不完整，这时保留行级 partial，skipped 只统计没能确定的条目。outputSources 给出来源。读取器仅提供流体或副产物时，通用主产物依然保留。primaryError 表示读取主展示栈时出现异常。

若安装了可选的 Create 读取器，砂砾粉碎配方能列出沙子、燧石和黏土球。液态巧克力压块配方提供流体原料用量。扩展只增加可观察的信息。需要核实实际游戏结果时，再用 mcplay 和 mcwatch 查看现场。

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
