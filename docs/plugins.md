# 项目插件

## 运行时迁移方向

新版本采用标准 Node.js 模块。Host 负责在正确的游戏线程筛选对象、读取数据、校验引用，Node 负责注册插件和处理数据。启动修改需要单独开启。插件加载前检查 Minecraft、加载器、模组 ID 与版本、适用端及插件 API。仅安装某个模组不足以证明兼容。

以下为迁移前版本的用法。

整合包有独有的自绘控件、机器状态或动态配方时，在项目的 `.mcbench/plugins/` 下写一个 JS 文件。Host 直接读文件。插件随项目提交，不需要 Gradle、打包、复制 JAR 或登记到工具链。通用扩展仍按 [Host](host.md) 的方式提供。

## 从一个文件开始

先在可信的开发副本中准备带插件运行环境的 Host。启动客户端或专服时传 `--bench --plugins`。默认目录是 **实例根目录** 下的 `.mcbench/plugins`，允许启动后再创建。源码和运行副本分离时传 `--plugins "$PROJECT/.mcbench/plugins"`，指定的目录需已存在。启动示例及登录方式见 [mcenv](mcenv.md)。

**信任范围**　JS 运行在游戏 JVM 内，有游戏进程的权限，可以调用 Java。只启用审过的本地目录。不要给下载的整合包默认打开此选项，不要把开发插件放进发布包。普通启动、单独的 `--bench` 和 `plan --check` 都不会执行项目插件。每次重启重新选择目录。

先用 `mcquery session` 核实 `directory`、`pid`、`plugins.directory` 和 `control.plugins`。例如，想知道某台机器的实际方块实体实现类，写入 `.mcbench/plugins/identify.js`。

```js
plugin.block("local:class", function (be) {
    return {implementation: String(be.getClass().getName())};
});
```

```sh
mcctl reload plugins
mcplay inspect --pos '[10,64,20]' --select '{"machine":{"from":"local:class"}}'
```

读 `views.machine.data.implementation`，再用 `mcjava` 和 `mcdecomp` 定位真实接口。改完文件再次重载。删除文件再重载即可卸载该文件的读取器。

## 运行时接口

每个普通 `*.js` 文件有独立的 Nashorn 15.4 环境，支持 ES6 的一部分。没有 Node.js 的 import、require 或 npm 包。运行时可用 `Java.type("完整类名")` 访问游戏、模组和 JVM 类。Minecraft 成员要使用当前运行环境的名称，Forge 1.20.1 正式版通常是 SRG 名。启动和重载时只注册回调，等回调收到游戏对象再读取。不要跨调用持有游戏对象、阻塞线程、发起网络请求或执行游戏操作。

读取器 ID 使用 `命名空间:名称`，例如 `local:work`。保留 `minecraft`、`forge`、`mcbench`、`be`。同类读取器不能重名，也不能覆盖已安装的读取器。跨端共用文件时，用 `if (plugin.client) { ... }` 包住客户端的类查找和注册。单人游戏的服务端读取器也在客户端进程内注册。

| 注册方式 | 在哪里调用 | 返回约定 |
| --- | --- | --- |
| `plugin.block(id, function (be, face) {…}, sided)` | `mcplay providers`、`mcplay inspect` | 服务端读取实际 BlockEntity，返回普通对象或 null。末参数可省，传 true 允许指定 face。无面时 face 为 null |
| `plugin.screen(id, function (screen, view) {…})` | `mcplay screen` | 客户端读当前 Screen，不适用时直接 return。用 view 描述摘要和可见控件 |
| `plugin.hud(id, function () {…})` | `mcplay hud` | 在客户端采样，返回普通对象或 null |
| `plugin.recipe(id, className, outcomes, inputs)` | `mcquery server recipe` | 服务端先按类或接口筛选实例。输入和产物分别读取，至少提供一个回调 |

### 自绘控件

- `view.describe(data)` 将对象放入 `extensions[id].data`。
- `view.add(kind, label, x, y, width, height, enabled, data)` 追加控件，用可见布局中的缩放 GUI 坐标，末项可省。kind 用小写字母开头，可含数字和下划线。进度条等只读元素传 false。
- `view.truncate()` 表示没有覆盖完整界面。屏幕外的元素会被跳过。用 `mcplay screen --kind progress --limit 4` 读取目标，再用现有 `mcplay click` 与新引用操作。读取器不提供新的点击处理器。
- 摘要、控件附加数据、方块和 HUD 结果用短小的 JSON 对象。字段名用英文字母开头，后续为字母、数字或下划线。单个对象最多 8,192 个字符、512 个节点、5 层深度。界面最多 256 行。

### 动态配方

只补当前实例缺失的材料、产物或属性。比如读取原版烧炼经验，写入一个普通 JS 文件后重载。

```js
plugin.recipe("local:xp", "net.minecraft.world.item.crafting.AbstractCookingRecipe",
    function (recipe, stack) {
        return {experience: recipe.m_43750_()};
    });
```

使用 `mcquery server recipe --id "$ID" --details` 看 `rows[0].extensions["local:xp"]`。回调拿到的是当前配方对象。

- `outcomes(recipe, stack)` 返回 null 跳过。返回对象时，`outputs` 放物品，`fluids` 放流体，`fluidInputs` 放流体原料，其他属性进入 extensions。物品可用 `stack(itemStack)` 转为含 id、count 和可用 NBT 信息的对象。流体至少给出 id、amount，输入还需从 0 开始的 slot。不要调用实际执行、匹配或随机抽取逻辑。
- `inputs(recipe)` 可省。需要补物品输入时返回 `[{ingredient: actualIngredient, attributes: {count: 3}}]`。ingredient 必须是运行时 Ingredient，attributes 可省。只有输入读取器时给 outcomes 传 null。已有其他读取器负责同一配方的输入时返回 null，两个读取器同时声明输入会报冲突。
- 缺字段表示未提供，明确的空数组表示已知没有该类输入或产物。只掌握部分结果时标 `partial: true`，流体输入不完整时标 `fluidInputsPartial: true`。无法可靠枚举物品输入时返回 null。Host 负责展开候选、处理标签、筛选和分页。
- 用一条已知命中和一条应排除的查询复核，查看 `partial`、`unresolved`、`inputSource` 和 `outputSources`。实际配方耗时还可能受机器影响。

## 重载与诊断

`mcctl reload plugins` 只重读已选目录。SDK 用 `await host.ctl.reload({scope: "plugins"})`。脚本路径和源码不能从套接字传入。顶层按文件名排序读取普通 UTF-8 文件，忽略点开头的文件，不递归、不跟随脚本链接。每个阶段最多 32 个文件，每个文件最多 256 KiB。

- 成功时 `completed` 为 true，Host 一次性换入所有读取器并更新 `hostReload`。重新获取界面和方块引用，按第一页重新查配方。注册成功尚不能证明行为正确。
- 读取、语法或注册失败时 CLI 退出 1。查看 `plugins.error` 的文件、行号和消息。保留上一组读取器及原有引用。首次加载失败时仍能连接、修改再重载。这里只保证注册表切换，脚本主动产生的外部副作用无法撤销。
- `mcquery session` 的 `plugins.active` 按文件列出已启用读取器。某次读取抛错时，检查原结果的 `reader_error` 或 `partial` 和 `plugins.readerErrors`。重载事件可用 `mcwatch --side host --kind reload --where '{"scope":"plugins"}'` 查看。

## 启动期修改

仅在读取器和现有操作都解决不了问题时，才写 `*.startup.js`。这类文件在 JVM 启动时加载，使用 `plugin.transform("完整类名", function (node) { … })` 注册目标。每个文件最多 16 个目标，同一个类只能注册一次。此时可用 `Java.type` 访问 JDK 与 ASM 9.7.1，不能依赖已加载的游戏对象。

回调收到类加载器处理过、即将由 JVM 定义的 ASM ClassNode。在 Forge 下可以看到 Mixin 合并后的实现。按方法描述符、指令上下文和唯一匹配核对版本。对不上就返回 false 丢弃修改，确认匹配并完成修改后返回 true。Host 重算最大栈和局部变量数并做基础数据流检查，插件仍需保持栈帧正确。回调或该检查失败时保留原始字节。错误的符号引用、栈帧或行为仍可能导致游戏启动失败，只在可丢弃副本使用。

`plugins.startup` 记录文件和目标类的 `pending`、`applied`、`skipped` 或 `error`。应用不代表实际行为已经验证。修改、增加或删除启动文件后，用 `mcctl reload plugins` 检测差异。看到 `plugins.restartRequired` 时重启该进程。运行时重载不会重复执行启动脚本，也不会改写已经定义的类。
