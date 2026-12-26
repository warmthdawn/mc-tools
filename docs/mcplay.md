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

```sh
mcplay inventory
mcplay screen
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

操作后重新读取界面和菜单。坐标使用 GUI 单位，截图同时提供像素尺寸。截图只写新文件。背包按钮调用只支持普通背包，创造模式可通过实际输入打开。菜单槽点击支持 left、right、shift，核对客户端预测与服务端变化。若 `sent` 为真或响应中断，要重新观察确认结果。按键和点击可能触发模组行为，工具不会自动重试。
