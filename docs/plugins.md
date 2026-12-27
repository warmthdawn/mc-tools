# 项目插件

可信开发副本可以从项目的 `.mcbench/plugins` 加载标准 Node.js 24.12+ 模块。直接写 `.mjs` 或含可擦除类型的 `.mts`。支持普通 ESM 导入、标准库和项目已安装的包。入口本身无需构建，也不用复制 JAR。随工具发布的 Java 扩展负责依赖加载器生命周期或模组原生 API 的部分，见 [Host](host.md)。

## 写一个读取器

在客户端或专服的 [mcenv 启动选项](mcenv.md#启动客户端) 中加入 `--bench --plugins`，默认使用实例根目录下的 `.mcbench/plugins`，该目录可以稍后创建。项目与运行副本分离时传 `--plugins "$PROJECT/.mcbench/plugins"`，指定的目录必须已存在。本次启动有效。普通 `--bench`、`plan --check` 不会执行项目模块。

运行 `mcquery session`，在返回的 `plugins.directory` 中创建 `identify.mjs`。以下读取器返回方块实体的完整类名和短类名，无需额外模组。

```js
// mcbench {"api":1,"id":"identify","side":"both","targets":[{"minecraft":"1.20.1","loader":"forge","mods":{}},{"minecraft":"1.21.1","loader":"neoforge","mods":{}}]}
import {basename} from 'node:path'

export default function register(plugin) {
  plugin.block('local:class', {select:{name:'$class'}}, ({name}) => ({
    implementation:name,
    simple:basename(name.replaceAll('.', '/'))
  }))
}
```

将下例坐标换成已加载的方块实体坐标，例如场景中一个箱子的位置。

```sh
mcctl reload plugins
mcplay providers
mcplay inspect --pos '[10,64,20]' --select '{"machine":{"from":"local:class"}}'
```

从 `views.machine.data` 获取类名。需要更多字段时用 [mcjava](mcjava.md) 查公开成员。修改入口或依赖后执行 `mcctl reload plugins`，删除入口再重载即可卸载。

**信任边界**　插件以当前用户身份运行。子进程隔离 JS 运行时和模块缓存，不提供权限沙箱。Host 可以调用本地模块声明的公开方法，名称看起来像读取器也可能有副作用。审阅入口及全部依赖，只为可信开发副本启用。不要把插件、工具或凭据放入整合包发行物。不要在回调访问网络、递归请求 Host、修改游戏或执行耗时工作。

## 兼容声明

第一行必须为 `// mcbench ` 后接单行 JSON。入口导入前检查下列字段。

| 字段 | 含义 |
| --- | --- |
| api、id | 插件 API 版本 1 和本阶段唯一的模块名 |
| side | 物理进程 client、server 或 both。集成服在 client 进程中，服务端查询可用 both |
| targets | 支持的完整组合，至少一项。每项由 minecraft、loader、可选 loaderVersion 和 mods 构成 |
| mods | 依赖的模组 ID 与准确版本。多个已支持的版本写为字符串数组。无模组依赖时明确写空对象 |

例如某个依赖只在两个版本上适配时可写 `"mods":{"example":["2.0.1","2.0.3"]}`。不同平台的约束各自匹配，游戏、加载器和模组版本必须同时命中同一项。缺失、未知和版本不符时跳过该入口，原因在 `plugins.skipped`。普通插件用实际 ModList，启动修改早于加载器初始化，只能用 mcenv 扫描到的已启用归档声明。

## 读取和处理数据

每个入口默认导出注册函数，参数含 client、minecraft、loader、loaderVersion、mods 和下列方法。使用 `plugin.方法(id, options, callback?)` 注册。ID 使用 `命名空间:名称`，同类不能重名。回调签名为 `(snapshot, params) => object | null`，也可以返回 Promise。省去回调时直接使用选取的结果，仅读取字段的请求无需往返 Node。返回 null 表示不适用。

使用 TypeScript 时可从 [SDK 声明](../sdk/index.d.mts) 通过 `import type` 引用 `PluginAPI`、`StartupPluginAPI`、`PluginManifest`。入口仍然是普通 .mts 文件。共享的模块放到子目录，通过相对路径导入，避免被当作独立入口。

| 方法 | 快照根对象 | 返回值与入口 |
| --- | --- | --- |
| block | 当前服务端方块实体 | `mcplay inspect` 的命名数据。`sided:true` 允许指定面 |
| screen | 当前客户端 Screen | `mcplay screen` 的 data、widgets、partial |
| hud | 客户端 Minecraft | `mcplay hud` 的附加数据 |
| recipe | 注册类型匹配的服务端配方 | `mcquery server recipe` 的输入、产物和补充属性 |
| query | 当前 MinecraftServer | `mcquery plugin local:info --args '{"page":1}'`。仅运行环境查询 |
| play | 本地世界的客户端 Minecraft | `mcplay plugin --id local:info --params '{"page":1}'`。仅玩家现场观察 |

query 与 play 必须给出 description，调用参数只交给 Node 回调。用 `mcquery session` 读 `plugins.operations` 中的名称、职责和描述，并核对会话的 operations。SDK 使用 `host.query.plugin(id,params)` 和 `host.play.plugin({id,params})`。客户端专属读取器在专服上自动跳过。插件不持有游戏对象，不提供新的游戏动作或任意代码执行命令。

### options

- `type` 可指定完整 Java 类名或接口，先按实例筛选。recipe 必填，可再给 `recipeId` 精确限定。已有同类 Java 读取器时，用 `whenMissing` 指定其 ID，Host 跳过重复注册并列出原因。没有隐式覆盖顺序。多个读取器同时声明输入依然是冲突。
- `select` 必填。字段名指向公开字段或无参方法链，例如 `{width:'getWidth()', label:'getTitle().getString()'}`。名称使用当前运行环境的实际映射。支持 `$class`、`$string`、`$stack`、`$face`、`$id`（配方 ID）与 `$ingredient`（本条配方内部的临时槽位编号）。超出 JS 安全整数的 Java long 返回十进制字符串。
- 选取子对象可写 `{from:'getState()', select:{value:'getValue()'}}`。读取集合或数组用 `{from:'getEntries()', each:{name:'getName()'}}`。嵌套 type 按对象或集合元素过滤。遇到 null 保留 null，`optional:true` 仅允许成员不存在，取值异常仍会报错。
- `format` 可用 string、class、stack、ingredient。例如 `{from:'getInput()',format:'ingredient'}`。静态入口用 `static` 指定完整类名。接受单个公开静态常量的方法用 `{call:'getInputs',constant:'example.api.Kind#ITEM'}`。多义重载会报错。所有路径仅来自本地注册声明。
- 只在有必要时注册回调。Host 在对象所属线程读取选定字段，回调只收到 JSON 值。每次快照最多 4,096 次字段或路径操作，每个集合最多 512 项。普通回调限时 250 毫秒。超时会停止本代 Node 进程，修正后重载。诊断写 stderr，标准输出专供协议使用。

### 界面与配方

界面返回 `{data, widgets, partial}`。每个控件有 kind、label、x、y、width、height、enabled 和可选 data。使用可见的缩放 GUI 坐标，只读元素设置 enabled 为 false。Host 统一生成引用并校验坐标，最多返回 256 行。点击继续使用 `mcplay click`。界面附加数据、方块、HUD 和命名操作的对象上限为 8,192 个字符、512 个节点、5 层。

以下读取器给烹饪配方补充经验值。Forge 1.20.1 的运行时成员名可用 `mcjava map 'AbstractCookingRecipe#getExperience()F'` 查询。

```js
// mcbench {"api":1,"id":"cooking","side":"both","targets":[{"minecraft":"1.20.1","loader":"forge","mods":{}}]}
export default function register(p) {
  p.recipe('local:xp', {
    type:'net.minecraft.world.item.crafting.AbstractCookingRecipe',
    select:{experience:'m_43750_()'}
  })
}
```

- `outputs`、`fluids`、`fluidInputs` 是数组。物品用 `$stack` 取得的对象，流体至少给出 id 和 amount，流体输入还需从零开始的 slot。其他属性放入 extensions 下对应 ID。
- `inputs` 的元素为 `{ingredient, attributes?}`，ingredient 来自本次快照的 `$ingredient`。Host 保留实际 Ingredient，用原生候选、标签和匹配逻辑检索。同一配方在本次处理中的输入和产物共享快照。
- 缺字段表示未提供，空数组表示已确认无此类输入或产物。只能部分读取时设置 partial 或 fluidInputsPartial。用已知命中和应排除项核对 partial、unresolved、inputSource 和 outputSources。

## 重载与诊断

`mcctl reload plugins` 或 `await host.ctl.reload({scope:'plugins'})` 只读启动时选中的目录。Host 创建新的 Node 进程，成功后一次替换整组注册并更新 hostReload。重新获取引用、游标。代码或注册错误时返回 completed 为 false，上一组注册与引用保留。查看 plugins.error、plugins.readerErrors、plugins.active、plugins.skipped 和 plugins.enabled。外部副作用无法撤销。每阶段最多 32 个入口文件，每个 256 KiB，忽略子目录、隐藏入口，不跟随入口文件链接。

## 启动期变换

没有启用启动变换时，普通重载不会读取启动入口。已启用但检测到启动文件无法读取时，`plugins.startupError` 和 `restartRequired` 会提示修复后重启，普通读取器仍可单独更新。若普通回调已因超时或主动退出停止 Node 进程，检查 `plugins.readerErrors` 后修复并重载。该进程中的其他回调也要等重载成功后才能继续使用。

仅在确实需要变更游戏内部行为时才额外提供 `--startup-plugins`。普通插件开关不执行 `*.startup.mjs` 或 `*.startup.mts`。启动入口使用同样的元数据和独立 Node 进程，导出函数注册 `plugin.transform(className,{methods:['name()V']},callback)`。只保留目标方法的指令摘要。描述符、上下文、唯一性不符必须返回 null。

回调收到 `{name,methods}`。methods 有 name、desc 以及已选方法的 instructions，索引忽略标签和栈帧。返回 `{method,at,constant}` 替换同类型 LDC 常量，或 `{method,at,after:[…]}` 在指定指令后插入有限的加载、取字段、栈和调用指令。变换在 JVM 定义类前执行。Host 检查基础数据流，检查失败时保留原始字节。错误的引用或语义仍可能使游戏无法运行，只在可丢弃副本中使用。查看 plugins.startup 和 startupSkipped。修改启动入口后用重载检查 restartRequired，修改导入的依赖也需要重启。
