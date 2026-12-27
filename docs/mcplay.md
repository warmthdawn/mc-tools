# mcplay

[连接本地开发实例](host.md#连接游戏) 后，先运行 `mcplay observe` 获取玩家、当前屏幕和准星目标。用 `mcquery session` 的 `operations` 判断当前是否可以操作。与游戏断开后，重新读取目标引用。

| 要看什么 | 命令 |
| --- | --- |
| 主手物品和附加数据 | `mcplay stack --hand main --nbt`，副手用 `off` |
| 背包第 12 号格 | `mcplay stack --slot 12`。编号 0–40，快捷栏 0–8 |
| 玩家位置与选中格 | `mcplay player`。切换快捷栏用 `mcplay select --index 0` |
| 当前界面控件 | `mcplay screen --limit 8` |
| 容器物品与光标 | `mcplay menu` |
| 准星处的 HUD 信息 | `mcplay hud` |
| 世界内玩家与实体 | `mcplay players`、`mcplay entities --id minecraft:zombie --center '[10,64,20]' --radius 12` |

## 界面

在单人世界里运行 `mcplay inventory` 打开普通背包。已有界面时直接读 `screen`。以下参数来自**当前界面**，切换页面或内容变化后重新获取。

| 取值位置 | 传给哪条命令 |
| --- | --- |
| `screen` 返回的 `ref` | `mcplay close --ref "$SCREEN"` 或 `mcplay key --ref "$SCREEN" --key enter` |
| `widgets[]` 中可用按钮的 `ref` | `mcplay click --ref "$WIDGET"` |
| 已聚焦输入框的 `ref` | `mcplay type --ref "$FIELD" --text 铁锭` |
| `screen` 返回的 `frame` | `mcplay click --frame "$FRAME" --x 120 --y 60 --button left`，坐标用缩放后的 GUI 单位 |
| `menu.slots[]` 中的 `ref` | `mcplay slot --ref "$SLOT" --mode shift`，也支持 `left`、`right` |

按坐标拖动或滚动时，传同一帧的坐标。每次操作后重新读 `screen`，再决定下一步。

```sh
mcplay drag --frame "$FRAME" --path '[[10,10],[15,16],[20,22]]'
mcplay scroll --frame "$FRAME" --x 80 --y 60 --amount=-1
```

### 控件和可选插件

`widgets` 默认取 32 项。按当前返回的 `kind` 或文字筛选，`page.more` 为真时用 `--offset` 续页。`widgetSource: none` 表示没有读到控件。先看 `mcquery session` 的 `screenReaders` 和当前界面的 `extensions`，遇到反复操作的自绘界面，可在项目中[添加读取器](plugins.md#界面与配方)。

| [Forge 扩展](host.md#forge-1201-通用扩展) | 可读字段 |
| --- | --- |
| `ftbquests` | `quest` 的依赖和完成状态，已打开的详情在 `extensions["ftbquests:screen"].data.viewed` |
| `ldlib` | `slot`、`tank`、`progress`。用 `data.slot` 对照 `menu.slots[].index` |
| `gtceu` | `deposit` 的已接收采样数和密度峰值的 `blockX`、`blockZ`、`peak` |

扩展控件需要 `enabled: true` 和[虚拟输入](#独立测试客户端的虚拟输入)才能按引用点击。点物品槽用 `slot`。

### 槽位回执

`menu` 返回槽位、光标和同步状态。`guiX/guiY` 是屏幕坐标，`menuX/menuY` 是容器内坐标。操作成功后用返回的新菜单继续，旧引用会失效。

| 返回值 | 如何处理 |
| --- | --- |
| `confirmation.source: server.packet` | 查看 `changedSlots` 和 `cursorChanged` 确认服务端实际变化 |
| `server.prediction_match` | 客户端预测与服务端读回一致，未捕获原始点击包 |
| `synced: false`、`stale_ref`、`menu_not_synced` | 重新读取菜单和引用 |
| `sent: true`、`unconfirmed` 或连接中断 | 操作可能已经生效。先核对物品和光标，再决定是否重试 |

### 截图去重

只有缺少关键视觉信息时才截图。读取当前 `frame` 后，第一次用 `mcplay capture --frame "$FRAME" --out view.png`。下一次传上一次的帧和图片 ID，输出文件选新路径。

```sh
mcplay capture --frame "$FRAME" --since-frame "$PREVIOUS" \
  --since "$IMAGE_ID" --out next.png
```

`skipped: same_frame` 表示跳过读取像素。观察自绘动画时省略 `--since-frame`。`unchanged: true` 表示 PNG 相同。这两种结果都不会写文件。HUD 截图省略 `--frame` 和 `--since-frame`，从 `image` 取 `imageId` 和 `path`。

同一 SDK 连接自动对 GUI 和 HUD 分别去重。`capture({frame, since:null})` 强制重取。未传 `out` 时通过 `png` 取图片，JSON 序列化会省略二进制。

## 方块与机器

将坐标换成已加载区块内的目标。专服默认主世界，可以传 `--dimension`。

```sh
mcplay blocks --center '[10,64,20]' --radius 4 --where '{"hasBlockEntity":true}'
mcplay at --pos '[10,64,20]'
mcplay providers
```

用 `at` 或 `blocks` 返回的 `ref` 设置 `BLOCK`。从 `providers` 选择读取器。以下示例要求目标公开相应物品或能量接口。

```sh
mcplay inspect --ref "$BLOCK" \
  --select '{"storage":{"from":"forge:items","face":"up","slots":[0,1]}}'
mcplay simulate --ref "$BLOCK" \
  --request '{"from":"forge:energy","face":"up","action":"receive","amount":100}'
```

单次扫描最多 4096 格，批量 `inspect --refs` 最多传 16 个引用。`simulate` 依赖模组正确实现模拟操作。机器专有数据可用 [plugin.block](plugins.md) 补充。

要右键方块，先 `mcplay aim --ref "$BLOCK"`，用 `mcplay observe` 核对准星，再 `mcplay use --ref "$BLOCK" --hand main`。需要操作特定表面位置时，用 `mcplay surface --ref "$BLOCK" --face north --uv '[[0.5,0.5]]'` 取候选点，在 `aim`、`hud` 和 `use` 中同时传 `--ref` 与 `--point`。普通攻击用 `attack --ref "$BLOCK"` 或 `attack --uuid "$ENTITY"`。

## 独立测试客户端的虚拟输入

按 [mcenv 启动步骤](mcenv.md#虚拟输入启动)加 `--bench --virtual`。游戏仍需要图形上下文。输入只发往该 JVM 的虚拟设备。仅在禁用多人游戏且没有网络连接的启动菜单，才能通过 `screen.read` 操作标题页和建档界面。已有存档可直接传 `--world 目录名`。

```sh
mcquery client bindings --text inventory
mcplay device --id key.inventory
mcplay bind --id key.inventory
```

- `device` 显示窗口、帧缓冲、GUI 尺寸和按键状态。`bind` 按实际绑定操作。如同一按键有多个有效绑定，核对后传 `--confirm`。
- 在世界中用 `mcplay move --direction forward --ticks 6` 移动，或用 `mcplay walk --to '[11.5,64,20.5]' --max-ticks 60` 直行。目标限同一高度附近、距离 24 格内。读取 `completed`、`reason` 和位置，遇到障碍要另选路线。
- 组合输入用 `mcplay input --sequence '[{"type":"tap","binding":"key.inventory"}]'`。界面内加 `--frame "$FRAME"`。每次 1–64 个动作，`down` 和 `up` 在同一序列内配对，等待合计最多 160 刻。中断后先检查界面，已处理的动作可能生效。
