# mcdev

检查磁盘文件或内存中的候选内容。检查不会写入实例、执行候选脚本或触发重载。[连接 Host](host.md#连接游戏) 后可以用当前实例的脚本引擎、配方反序列化器和命令树。

## 先检查一段内容

用 `-` 从标准输入读取，用 `--path` 指定它将放入的相对路径。下面检查一条函数命令。1.21.1 将 `functions/` 改为 `function/`。

```sh
printf '%s\n' 'say hello' | mcdev check - --path data/demo/functions/hello.mcfunction
```

检查已有文件时，读取根目录依次取 `--pack`、`MC_PACK`、当前目录。以下命令按项目实际存在的文件选用。

```sh
mcdev check --pack "$PACK_ROOT" assets data pack.mcmeta
mcdev check kubejs/server_scripts/recipes.js --details
mcdev check scripts/example.zs --stage crafttweaker
mcdev check --offline pack.mcmeta
```

`--offline` 强制只做本地检查。脚本阶段从目录推断，也可传 `--stage`。使用额外的已注册脚本引擎时，传 `--type 引擎名`。使用脚本或游戏检查前先核对 `mcquery session` 的 `scripts` 和 `operations`。

## 按返回值处理

| 退出码 | 含义 | 下一步 |
| --- | --- | --- |
| 0 | `passed` | 已列出的检查通过。写入改动后按需[重载](mcctl.md#重载和执行命令)或重启并查结果 |
| 1 | `failed` | 从 `files[].diagnostics` 的路径和行列定位错误 |
| 2 | 调用失败 | 检查参数、文件、连接和返回的 `error` |
| 3 | `partial` 或 `unsupported` | 核对 `diagnostics` 和 `skipped`。即使 `errors` 为零也可能缺引擎或有未解析的引用 |

只有 `passed` 的 `ok` 为 true。`diskPath` 是实际文件，`path` 是逻辑路径。行列从 1 开始。加 `--details` 查看引用和内联配方。遇到名称或重载问题，按 `lookup` 或 `suggestions[].lookup` 的 `source`、`topic` 和 `args` 用 [mcquery](mcquery.md#从用途查到可调用的脚本接口) 继续查。

## 检查范围

| 输入 | 能检查的内容 | 遇到未完成项时 |
| --- | --- | --- |
| KubeJS | 当前 Rhino 编译，直接写出的事件、方法、构造器和参数数量 | 查 `arity`、`arities` 和 `variadicFrom`。动态属性和分支要实际运行 |
| CraftTweaker | ZenScript 解析和对应 loader 的尖括号表达式 | `bracket_unavailable` 时按位置和前缀核对运行上下文 |
| mcfunction | 逐行按服务端命令树和函数权限解析 | 目标选择器和执行效果需要在世界里确认 |
| 资源包 | JSON、包元数据、模型和方块状态引用、语言值、PNG 文件块 | 新模型和贴图放入同一批。其余引用需要客户端，渲染需另看游戏 |
| 数据包 | JSON、包元数据、标签解码和配方反序列化 | 检查目标版本目录和条件加载，重载后用 `mcquery server recipe` 查生效内容 |

1.20.1 的标准目录是 `recipes/`、`functions/`、`tags/items/`。1.21.1 对应 `recipe/`、`function/`、`tags/item/`。

KubeJS 的 `event.custom({...}).id("demo:new")` 可将纯字面量交给当前配方反序列化器。看 `checks` 中 `context` 为 `kubejs` 的记录。省略 ID 时会标 `syntheticId`。依赖变量或计算的对象可能标为 `dynamic_recipe`。

每批最多 128 个文件、16 MiB、64 个不同的引用查询和 64 条内联配方。文本单文件上限 512 KiB，PNG 为 8 MiB。目录检查跳过隐藏文件和无关后缀，不跟随符号链接。
