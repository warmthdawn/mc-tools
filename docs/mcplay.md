# mcplay

读取特定世界和玩家，向本地测试客户端发送操作。命令统一支持 `--session DIR` 或 MCBENCH_DIR。参数也可用 `--args '{"hand":"off","nbt":true}'`。仅列操作时运行 `mcplay --help`。以下示例中的引用来自上一步输出。

```sh
mcplay observe
mcplay player
mcplay stack --hand main --nbt
mcplay stack --slot 12
mcplay select --index 0
mcplay turn --yaw 45 --pitch 20
mcplay hud
mcplay capture --out first-look.png
mcplay players
mcplay entities --id minecraft:zombie --center '[10,64,20]' --radius 12
```

`observe` 在客户端线程抓取玩家、屏幕、焦点和十字准星。目标的 `ref` 由服务端核对位置和方块 ID 后签发。手持与槽位返回实际物品栈，空槽有 `empty` 标记。背包编号 0 到 40，快捷栏 0 到 8。用 `mcquery client item --id …` 取得同种物品的默认样本。

## 方块与机器

```sh
mcplay blocks --center '[10,64,20]' --radius 4 --where '{"hasBlockEntity":true}'
mcplay at --pos '[10,64,20]'
mcplay providers
mcplay inspect --ref "$BLOCK" --select '{"storage":{"from":"forge:items","face":"up","slots":[0,1]},"power":{"from":"forge:energy","face":"unsided"}}'
mcplay simulate --ref "$BLOCK" --request '{"from":"forge:energy","face":"up","action":"receive","amount":100}'
mcplay surface --ref "$BLOCK" --face north --uv '[[0.5,0.5]]'
mcplay aim --ref "$BLOCK"
mcplay observe
mcplay use --ref "$BLOCK" --hand main
```

`at`、`blocks`、`inspect`、`simulate`、`players` 和 `entities` 提供服务端诊断。独立服务器默认主世界，可用 `--dimension` 指定。只读已加载区块。一次扫描最多 4096 格，批量 `inspect --refs '["…","…"]'` 最多 16 个引用。`simulate` 只调用 Forge 能力接口的模拟分支，依赖模组正确实现该约定。

`surface` 根据轮廓给候选点。精确操作在 `aim`、`hud`、`use` 上同时传 `--ref` 和 `--point '{"face":"north","local":[0.5,0.5,0],"tolerance":0.015625}'`。`use` 重新核对实际射线。可在 point 中指定 item、sneaking、state、region。普通 `attack` 是一次点击，可以约束方块 ref 或实体 uuid。已死亡时 `respawn` 仅用于非极限世界。

## 界面

用 `mcenv client start --bench --virtual` 启动本地单人副本，登录世界前先查 `mcquery session`。如果 `operations` 含 `screen.read`，可以用 `mcplay screen` 从标题页进入单人存档列表、创建世界或处理确认框。进入世界后重新读引用。已有存档可以直接传 `--world 目录名`。虚拟输入、多人游戏被禁用、没有网络连接和世界，是启动菜单操作的前提。此时不提供玩家操作。标题页替换模组的自定义页面可能没有这些能力。

```sh
mcplay inventory
mcplay screen
mcplay screen --kind quest --text 蒸汽 --limit 4
mcplay screen --kind tank
mcplay capture --frame "$FRAME" --out inventory.png
mcplay click --ref "$WIDGET"
mcplay click --frame "$FRAME" --x 120 --y 60 --button left
mcplay drag --frame "$FRAME" --path '[[10,10],[15,16],[20,22]]'
mcplay scroll --frame "$FRAME" --x 80 --y 60 --amount=-1
mcplay type --ref "$FOCUSED_FIELD" --text 铁锭
mcplay key --ref "$SCREEN" --key enter
mcplay menu
mcplay slot --ref "$SLOT" --mode shift
mcplay close --ref "$SCREEN"
```

先用 `screen` 读控件，`menu` 读物品和光标，`inspect` 查机器实际库存。背包按钮只支持普通背包，创造模式可通过实际输入打开。

### 控件和可选插件

遇到没有读取器的自绘界面，可在项目里用 [plugin.screen](plugins.md#界面与配方) 读取实际布局，热重载后保持原界面继续查。要从服务端读机器进度，用 `plugin.block` 注册读取器，在 `mcplay inspect` 的 select 内指定其 ID。

`widgets` 默认取前 32 项，用 `--kind`、`--text`、`--offset`、`--limit` 缩小范围或续页。文字检索也匹配控件的附加数据，例如任务 ID。分页保留原始 `ref`。坐标使用缩放后的 GUI 单位。`widgetSource: none` 表示没有读到控件，仍可能有自绘内容。用 `mcquery session` 查看 `screenReaders`，再看当前界面 `extensions` 的状态。插件报告 `partial` 或 `reader_error` 时保留其他来源的结果。

| 可选扩展 | 在当前界面可读取的内容 |
| --- | --- |
| `ftbquests` | 可见的 `quest`、前置 ID、队伍完成情况和能否开始。点开后 `extensions["ftbquests:screen"].data.viewed` 有说明及任务进度，`task` 和 `reward` 提供图标位置 |
| `ldlib` | 客户端布局中的 `slot`、`tank`、`progress`、按钮和标签。槽位的 `data.slot` 可与 `menu.slots[].index` 对照。储罐有容量、流体和数量 |
| `gtceu` | 探矿仪已收到的地图数据。用 `--kind deposit --text 铜` 筛选。每种资源有采样数、最高密度格的 `blockX`、`blockZ` 和该格样本数 `peak`。不推测深度。扫描中数据会变化 |

扩展里的 `enabled: true` 表示可以向控件发送点击。以 `--virtual` 启动隔离客户端后，`click --ref` 会移动虚拟指针，等待悬停生效，再次校验控件后点击。控件的业务结果以打开的详情、进度或物品变化为准。只读控件和物品槽不会接收这种点击。

### 槽位回执

`menu` 返回服务端物品栈、当前光标和客户端槽位位置。可见槽位的 `guiX/guiY` 是屏幕上的左上角，`menuX/menuY` 相对容器。槽位引用只对应本次版本。客户端与服务端各自保留完整快照，检查物品、数量和服务端的共享标签，允许客户端多出缓存字段。

`slot` 支持 left、right、shift。成功后可直接使用返回的新菜单。优先用 `confirmation.source = server.packet` 核对本次本地点击包在服务端实际改变的 `changedSlots` 和 `cursorChanged`。若无法观察原始包，只接受客户端预测与服务端读回严格相符的变化，标记为 `server.prediction_match`。工作台会短暂等待延迟更新。

遇到 `synced: false`、`stale_ref` 或 `menu_not_synced` 时重新读菜单。若 `sent: true`、`unconfirmed` 或连接中断，先对照背包和光标确认结果，避免重复操作。工具不会重放输入。

### 截图去重

只有缺少关键视觉信息时才取一张图。CLI 用 `mcplay capture --frame "$FRAME" --since-frame "$PREVIOUS" --out next.png`。当前引用仍有效且界面状态未变时，返回 `skipped: same_frame`，不读取像素。若要观察自绘动画，省略 `--since-frame`。GUI 和 HUD 都可传 `--since "$IMAGE_ID"`，完全相同的 PNG 返回 `unchanged: true`。两种情况都不写新文件，已有文件也不会被覆盖。

同一个 SDK 连接会自动记住 GUI 与 HUD 各自的上一次标识。`capture({frame, since:null})` 强制重取。未传 `out` 时可直接访问 `png` 字段，普通日志、对象展开和 JSON 序列化省略二进制。HUD 的标识和文件路径在 `image` 对象内。结构化帧只覆盖可读取的状态，不能用来判断所有自绘动画是否静止。

## 独立测试客户端的虚拟输入

构建时运行 `node scripts/host.mjs --virtual`，启动测试副本时给 mcenv client start 同时传 --bench 和 --virtual。需要从启动时启用。游戏仍需可用的图形上下文。本组件对 LWJGL 3.3.1 的 Java 绑定设置隐藏的窗口和逻辑焦点，保留渲染与事件循环。输入仅在被启动的测试 JVM 内传递，没有系统鼠标、键盘或剪贴板操作。其他模组绕开 GLFW 调用原生库、AWT 或外部窗口时无法保证隔离。不要把这一模式当作无图形环境部署方案。

```sh
mcquery client bindings --text inventory
mcplay device --id key.inventory
mcplay bind --id key.inventory
mcplay move --direction forward --ticks 6 --sprint
mcplay walk --to '[11.5,64,20.5]' --max-ticks 60
mcplay input --sequence '[{"type":"down","key":"left.shift"},{"type":"scroll","dy":1},{"type":"up","key":"left.shift"}]'
mcplay input --frame "$FRAME" --sequence '[{"type":"move","x":120,"y":80},{"type":"tap","button":"left"}]'
```

- device 返回窗口、帧缓冲、GUI 三组尺寸，键鼠轮询状态和当前界面。通过 --id 查看同键绑定的活动状态。bind 按配置解析，多个有效同键绑定需显式 --confirm。使用修饰键的组合可提供原始按键序列。F2 和 F11 保留。
- input 一次接受 1 到 64 个动作。down、up、tap、repeat 选 key、button 或 binding，按住与松开需要在同一序列配对。wait 的 ticks 合计最多 160。文本用 text，GUI 坐标用 move，窗口相对位移用 moveBy，滚轮用 scroll。界面中需要传当前 frame。屏幕切换、超时、玩家变化会中断未完成的动作。中断时清除按住状态，避免向新界面补发松开事件。模组可能已经处理了前半段输入，先观察再决定后续操作。
- move 用实际方向键绑定，walk 只在短距离、近似同一高度朝目标直行，距离最多 24 格。遇到遮挡会返回 blocked。没有自动寻路或传送。检查 completed、reason 和服务端位置，确认角色是否真正到达。

