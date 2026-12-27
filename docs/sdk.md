# JS / TS SDK

用 Node.js 24.12+ 运行 `.mjs` 或仅含可擦除类型的 `.ts`。工具目录内可以 `import {mcbench} from 'mc-tools'`，其他项目按相对路径导入 `sdk/index.mjs`。参数和返回类型见 [index.d.mts](../sdk/index.d.mts)。

## 运行示例

在工具目录执行。用 `MC_PACK` 指向实例，查询游戏时先[连接 Host](host.md#连接游戏)。

| 命令 | 需要的环境与输出 |
| --- | --- |
| [`node examples/recipe.ts minecraft:bread minecraft:wheat`](../examples/recipe.ts) | 服务端。按配方 ID 查详情，第二个参数可选，用于核实原料 |
| [`node examples/inspect.mjs`](../examples/inspect.mjs) | 单人世界。读取手持物、同 ID 的默认物品和标签 |
| [`node examples/kubejs.ts minecraft:crafting_shaped`](../examples/kubejs.ts) | Forge 的 KubeJS 扩展。查询构造器、方法和内存中的脚本检查结果 |
| [`node examples/replace-recipe.ts 0.25`](../examples/replace-recipe.ts) | Create 配方与 KubeJS。为砂砾粉碎生成调整燧石概率的候选，保留其他产物，不写文件 |

最后一个示例在有 Host 时先查服务端，再与唯一磁盘声明对照。原料、产物、数量、概率或加工时间不一致时会停止。无 Host 时仅预览文件改动。脚本文本在 `code`，检查状态在 `result`，处理方式见 [mcdev](mcdev.md#按返回值处理)。

## 一次连接中组合多条命令

下面读取主手物品并查询它的用途。保存到工具目录下的 `held.mjs`，进入本地单人世界后执行 `node held.mjs`。

```js
import {mcbench} from 'mc-tools'

const host = await mcbench.connect()
try {
  const held = await host.play.stack({hand:'main'})
  if (held.empty) {
    console.log('主手为空')
  } else {
    const page = await host.query.server.recipe({input:held.id, limit:5})
    console.log(JSON.stringify({
      item:held.id,
      recipes:page.rows.map(row => row.id),
      partial:page.partial,
      nextCursor:page.nextCursor
    }))
  }
} finally {
  host.close()
}
```

`connect()` 默认读取 `MCBENCH_DIR`，也可以传 `{session, timeoutMs}`。以上只取第一页。要枚举完整结果，用相同条件加 `cursor:page.nextCursor`，按[配方续页说明](mcquery.md#续页与未判定项)处理。

同一连接按顺序发送请求。首次使用 `watch` 时会另开连接。`close()` 只关闭连接。网络或参数错误会抛出带 `code` 和 `detail` 的异常。若 `detail.delivery` 为 `unknown`，先回读现场再决定是否重试。

## 常用调用

CLI 的多词选项转成 camelCase，例如 `--run-id` 用 `runId`。多值传数组。

| 任务 | 调用 |
| --- | --- |
| 实例与依赖 | `await mcenv.inspect({directory})`、`await mcenv.mods({directory, why:id, tree:true})` |
| 下载计划 | `await mcget.plan([project], {directory})`。从清单导入用 `await mcget.plan([], {from, directory})` |
| 文件与归档 | `await mcrg.search({pack, ref:[id], nested:true})`、`await mcrg.cat(row.path, {pack})` |
| 查看 Java 实现 | `mcjava.callers(symbol, {paths:['mods'], mapped:true})`、`mcdecomp.read(row.path, {method:row.caller})` |
| 比较 NBT | `mcnbt.diff(before, after, {path:'/Data'})`，参数为已解析的标签树 |
| 候选文件 | `await host.dev.check({files})`，`files` 是相对路径到内容的对象。仅本地检查用 `await mcdev.check({files})` |
| 等待界面打开 | 动作前 `const after = await host.watch.mark()`，动作后 `await host.watch.read({after, kind:'menu.open', wait:1500})` |
| 读取控件与移动物品 | `await host.play.screen({limit:8})`、`await host.play.slot({ref, mode:'shift'})` |
| 限时加速 | `await host.ctl.withSpeed({rate:4, seconds:30}, run)` |
| 重载项目插件 | `await host.ctl.reload({scope:'plugins'})`，查看 `completed` 和 `plugins.error` |

客户端启动参数中的 `auth` 通过内存传入，字段见 [mcenv](mcenv.md#启动客户端)。启用[项目插件](plugins.md)时传 `{bench:true, plugins:true}`，也可将 `plugins` 设为可信目录。启动期变换需要再传 `startupPlugins:true`。
