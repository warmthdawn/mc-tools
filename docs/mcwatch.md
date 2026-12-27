# mcwatch

[连接 Host](host.md#连接游戏) 后，用 `mcwatch --kind player.hands --follow` 持续观察手持变化。每行是一个 JSON 批次，按 Ctrl+C 停止。

## 等待一次操作的结果

1. 操作前运行 `mcwatch mark`，将返回的 `stream` 和 `cursor` 分别赋给 `STREAM` 和 `CURSOR`。
2. 在游戏内或用 [mcplay](mcplay.md) 操作。
3. 用同一标记读取后续事件。下面只等制作面包的事件，最多 5 秒。

```sh
mcwatch --stream "$STREAM" --after "$CURSOR" --kind item.craft \
  --where '{"stack":{"id":"minecraft:bread"}}' --wait 5000 --limit 1
```

- `rows` 为空表示这次没读到匹配项。`--wait` 单位为毫秒，单次最多 30000。
- `more` 为真时，带新 `cursor` 续读。过滤掉的事件也消耗游标。每个世界保留最近 1024 条，`dropped > 0` 表示有缺口。切换世界后重新取标记。
- `--where` 匹配事件的 `data`。对象按给定字段递归匹配，数组和标量要求相等。最多 6 层、32 个值。`--kind block` 同时匹配 `block.use`、`block.hit`、`block.break` 和 `block.place`。

## 选择事件

| 目标 | `--kind` | 需要核对的内容 |
| --- | --- | --- |
| 界面或手持变化 | `screen.change`、`player.hands` | 相邻游戏刻的差异，手持只比较 ID、数量和选中格 |
| 打开或关闭容器 | `menu.open`、`menu.close` | 实际槽位再读 `mcplay menu` |
| 物品拾取、合成、烧炼 | `item.pickup`、`item.craft`、`item.smelt` | 事件里的物品栈 |
| 方块交互或实体死亡 | `block`、`entity.death` | 事件触发时的取消状态 |
| Host 发送输入 | `input.sent` | 只记录发送尝试，用 `mcplay observe` 确认结果 |

脚本可将 `const after = await host.watch.mark()` 得到的对象直接传给 `host.watch.read({after, kind:'menu.open', wait:1500})`。见 [SDK 示例](sdk.md)。
