# mcdev

用当前 Host 检查候选代码、资源包和数据包。候选内容保留在内存中，不会写进实例、执行脚本或触发重载。查询环境里已存在的绑定、配方构造器和类成员请用 [mcquery](mcquery.md)。

```sh
mcdev check kubejs/server_scripts/recipes.js
mcdev check scripts/example.zs --stage crafttweaker
mcdev check data/my_pack/functions/init.mcfunction
mcdev check assets data pack.mcmeta
printf '%s\n' 'ServerEvents.recipes(e => { e.remove({id:"demo:old"}) })' |
  mcdev check - --path kubejs/server_scripts/example.js
mcdev check --offline pack.mcmeta
mcdev check --pack "$MC_PACK" --details scripts/example.zs
```

默认 CLI 汇总每个文件的已通过检查和引用数量，保留错误、提示、跳过项和检查限制。--details 展开引用与内联配方的坐标。SDK 默认保留详细记录，传 details:false 可获得紧凑结果。磁盘候选的读取根目录依次选 --pack、MC_PACK、当前工作目录。diskPath 是实际读取的路径，path 是逻辑路径，resourceId 标识资源。支持嵌套数据包，并检查 recipe 和 recipes 下的配方。1.20.1 使用 `recipes/`、`functions/` 和 `tags/items/`，1.21.1 使用 `recipe/`、`function/` 和 `tags/item/`。连接对应 Host 时会提示不匹配的配方、函数和已知原版标签目录。独立代码片段仍可单独解析。对 Host 已注册的其他脚本引擎，可用 --type 引擎名 显式选择。扩展声明只能用于选择已注册检查，不会让工具从整合包加载本地检查代码。

提供 MCBENCH_DIR 或 `--session DIR` 连接运行时。无需先落盘即可传入多文件候选。

```js
const report = await host.dev.check({ files: {
  'kubejs/server_scripts/demo.js': 'ServerEvents.recipes(e => { e.remove({id:"demo:old"}) })',
  'data/demo/functions/hello.mcfunction': 'say hello'
}})
for (const file of report.files) {
  for (const issue of file.diagnostics) {
    console.log(file.path, issue.line, issue.column, issue.message)
    const lookup = issue.suggestions?.[0]?.lookup ?? issue.lookup
    if (lookup?.args) {
      const {source, topic, args} = lookup
      console.log(await host.query[source][topic](args))
    }
  }
}
```

| 输入 | 已检查范围 | 还需确认 |
| --- | --- | --- |
| KubeJS | 目标 Rhino 编译。识别直接写出的事件注册、回调方法和配方构造器，按阶段复用 mcquery 检查名称和参数数量 | 动态属性、类型转换、分支和执行结果 |
| CraftTweaker | 实例内的 ZenScript 解析器及该 loader 的 bracket 解析器 | 预处理器、完整类型解析和行为 |
| mcfunction | 服务端函数命令树与函数权限，逐行解析 | 实际选择器结果与执行效果 |
| 资源 | JSON、重复字段、包元数据、模型解析、方块状态和模型引用、语言值、PNG 文件块 | 烘焙、像素解码和渲染结果 |
| 数据 | JSON、包元数据、标签编解码器、配方反序列化 | 条件加载、包顺序和完整重载 |

例如 `event.custom({...}).idd("demo:new")` 可定位到 `ServerEvents.recipes/custom` 返回值上的成员。遇到拼写错误时，diagnostics 保留原始 lookup，并在 suggestions 中给出可以直接交回 query 的候选。参数数量不匹配时可读 arity、arities 和 variadicFrom。只分析能直接识别的调用，每个候选最多保留 64 个引用，每批最多 64 种查找。引用提取失败、超限或重载结果未读完时，会在 skipped 中标记。不会依据建议自动修改代码。

在服务端配方回调中，`event.custom({...}).id("demo:new")` 的纯字面量对象会直接交给当前 Host 的配方反序列化器，结果放进同一文件的 checks，context 为 kubejs。通用 JSON 配方函数的单对象写法也可检查。检查不执行候选或后续链式改动。省略字面量 ID 时使用临时 ID，并返回 syntheticId。反序列化不通过会给出调用位置和 warning，整体为 partial。变量、函数调用、访问器、重复键或超出提取范围的对象会标为 dynamic_recipe。每批最多检查 64 条内联配方。

按目录或文件后缀推断类型。用 `--path` 指定相对逻辑路径，用 `--type` 覆盖类型。脚本阶段从目录推断，默认 server 或 crafttweaker。一个批次支持 128 个文件，总计 16 MiB，文本单文件 512 KiB，PNG 8 MiB。目录检查跳过隐藏文件和无关后缀，不跟随符号链接。新增贴图和模型优先在同批 assets 中解析，其他引用查加载中的客户端。数据和脚本的动态加载顺序不会重演。

CraftTweaker 有些尖括号处理器需要正在执行的脚本或当前服务端注册表。若处理器抛出异常，检查会保留表达式的位置、前缀与错误种类，标为 bracket_unavailable，继续解析后续语法。这个警告会使文件变为 partial。单个检查器的 driver_error 放在该文件的 skipped，后续文件继续检查。会话断开等传输错误仍会终止请求。

只有 status 为 passed 时 ok 才为 true。顶层 skipped 汇总跳过的检查数量。files 中逐个给出 checks、diagnostics、skipped 和各项限制。行列从 1 开始，上游未报告的位置可以为空。脚本静态引用不匹配会产生 warning 并使整体成为 partial，动态扩展可能提供额外写法。这时即使 errors 和 skipped 都是零，也要先检查 diagnostics。passed 表示列出的检查已通过，失败返回 1，调用错误返回 2，无法完整执行检查的 partial 或 unsupported 返回 3。缺少 Host 时只做本地可执行的检查。
