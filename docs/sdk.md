# 脚本接入

使用 Node.js 24.12+ 的 ESM，支持 .mjs 与可直接擦除类型语法的 .ts。仓库内以 `import {mcbench} from 'mc-tools'` 自引用。仓库外的本地脚本按相对路径导入 sdk/index.mjs 即可。所有类型声明见 [index.d.mts](../sdk/index.d.mts)。运行脚本无需安装 TypeScript、IDE 或语言服务器。

## 选入口

| 脚本里的调用 | 返回值 |
| --- | --- |
| `await mcenv.inspect({directory})` | 与命令行同形的实例声明 |
| `await mcenv.mods({why:'create', tree:true})` | 本地直接与间接依赖方 |
| `await mcenv.session({directory,runId})` | 受管进程的私有会话目录 |
| `await host.query.server.recipe({output:'minecraft:stick',details:true})` | 当前途径、各原料槽的候选、产物与覆盖范围 |
| `await host.query.server.recipe({input:'minecraft:oak_planks'})` | 当前用途、首个命中槽、展示产物和未判定原因 |
| `await host.play.screen({kind:'tank',limit:4})` | 当前界面可见的储罐控件和读取覆盖情况 |
| `await host.play.slot({ref,mode:'shift'})` | 新菜单引用及本次操作的槽位变化回执 |
| `await host.ctl.withSpeed({rate:4,center:[3,64,5],radius:0},run)` | 在回调期间加速指定机器，退出时释放租约 |
| `await host.ctl.reload({scope:'plugins'})` | 重读[项目插件](plugins.md)。核对 completed、plugins.error 和 plugins.restartRequired |
| `await mcrg.search({pack,ref:['minecraft:iron_ingot','minecraft:gold_ingot'],type:'loot',nested:true})` | 文件中显式写出的引用与位置 |
| `await mcrg.cat(row.path,{pack})` | 原始文本 |
| `mcjava.callers(symbol,{paths:['mods'],mapped:true})` | 定位到的调用者和检索范围 |
| `mcdecomp.read(path,{method:symbol})` | 带来源的 files 数组和 code |
| `mcnbt.read(path,{path:'/size'})` | 带类型的 SNBT 与转换告警 |
| `mcnbt.diff(before,after,{path:"/Data"})` | 两棵标签树中产生变化的字段、类型与值 |
| `await mcdev.check({files})` | 本地检查，无 Host 的阶段明示跳过 |
| `await mcbench.connect({session})` | 共享同一游戏会话的 query、play、watch、ctl、dev |

参数名用 camelCase，例如 CLI 的 --loader-version 对应 loaderVersion，--run-id 对应 runId。多值选项传数组。mcget.plan 和 mcget.add 的第一个参数是项目数组，按整包导入可传空数组和第二参数 `{from, directory}`。下载与进程接口的参数和结果经结构化传输，不经过 shell。客户端启动在内存中传 auth 对象，字段见 [mcenv](mcenv.md)。切勿把凭据硬编码进脚本。

## 界面观察

先查 [mcplay 控件及菜单](mcplay.md#控件和可选插件)。需要看到未知图形时，给同一个 `play` 连接重复传入当前 `frame`，它会跳过没变化的界面。只在结果里确实返回了新路径时查看文件，批量操作可在最后选择一张。

```js
const screen = await host.play.screen({text:'蒸汽',limit:4})
if (screen?.widgetSource === 'none') {
  const result = await host.play.capture({frame:screen.frame, out:`ui-${Date.now()}.png`})
  if (result.path) console.log(result.path)
}
```

## 一次玩家操作

```js
import { mcbench } from 'mc-tools'
const host = await mcbench.connect()
try {
  const {play, query, watch} = host
  const scene = await play.observe()
  const held = await play.stack({hand:'main'})
  const item = held.id ? await query.client.item({id:held.id}) : null
  if (scene.target?.ref && scene.target.id === 'minecraft:chest') {
    const after = await watch.mark()
    const sent = await play.use({ref:scene.target.ref})
    const events = await watch.read({after, kind:'menu.open', wait:1500})
    const screen = await play.screen()
    console.log(JSON.stringify({item, held, sent, events, screen}))
  }
} finally {
  host.close()
}
```

SDK 脚本在游戏进程外运行。客户端和专服的启动参数可以传 `{bench:true,plugins:true}` 或将 plugins 设为可信目录路径。项目插件使用独立 Node.js 进程。启动修改另传 `startupPlugins:true`。`host.query.plugin(id,params)` 查询运行时，`host.play.plugin({id,params})` 读取玩家现场。通过 `(await host.query.session()).plugins` 检查状态。

连接按顺序发送请求，watch 首次使用时另开一条连接。事件批次的 dropped 需要单独处理。close 关闭连接，不退出游戏。收到 sent 或 delivery unknown 时先重新观察，避免重复点击。网络或参数错误会抛出带 code 和 detail 的异常。mcget.add 待复核时保留计划供后续处理。mcdev 候选诊断作为正常结果返回。

## 可直接运行的示例

- [recipe.ts](../examples/recipe.ts) 直接向 Host 查已加载的配方。第一个参数为配方 ID，可选第二个参数为待核实的原料。未连接 Host 时明确报错，不扫描本地目录。
- [replace-recipe.ts](../examples/replace-recipe.ts) 从一份明确的原始配方生成 KubeJS 替换候选，只调整燧石概率。
- [inspect.mjs](../examples/inspect.mjs) 对比当前手持和默认样本，查同一 ID 的标签。
- [kubejs.ts](../examples/kubejs.ts) 定位配方构造器、事件方法，检查内存中的候选脚本，不改实例。

```sh
node examples/recipe.ts minecraft:netherite_sword_smithing minecraft:diamond_sword
node examples/inspect.mjs
node examples/kubejs.ts create:mixing
```

### 从真实配方生成替换候选

`node examples/replace-recipe.ts 0.25` 有 Host 时先读当前砂砾粉碎配方，再定位唯一声明并核对原料、产物、数量、概率和加工时间。两者不同则停止。确认燧石产物唯一后，仅替换它的 chance，保留配方 ID、原料、时间和其他产物。输出里的 code 就是准备给 KubeJS 的脚本文本。临时 JSON 仅用于调用配方反序列化检查。两份候选都留在内存，不会同时安装两种改写。没有 Host 时只能预览原始文件的变更，结果标记为 file，检查未完成会退出 3。详见 [replace-recipe.ts](../examples/replace-recipe.ts)。

