# mcwatch

读 Host 已捕获的事件。Client 侧有输入发送与界面变化，服务端有 Forge 事件和每 tick 采样的手持变化。不会解析日志、收集聊天、保存截图或自动执行操作。

```sh
mcwatch mark
mcwatch --kind block --side server --after 12 --wait 3000
mcwatch --kind player.hands --follow
```

`mark` 返回 stream 和 cursor。在动作前取标记，动作后传入 `--stream ID --after CURSOR` 读取后续记录。默认从保留历史开始。按 kind 整段前缀过滤，例如 block 会匹配 block.use。等待以毫秒计，单次最多 30 秒。持续读取每行返回一个 JSON 批次。SDK 的 `watch.read({after: mark})` 可以直接使用标记。

- 每个世界最多保留最近 1024 条。cursor 覆盖已扫描的记录，包含被过滤的记录。more 为真可继续翻页。dropped 大于零表示游标和保留窗口之间有缺口。切换世界会更换 stream。
- input.sent 记录 Host 发出输入的尝试。screen.change 和 player.hands 是相邻 tick 的差异，手持仅比较 ID、数量和选中格。block.use、block.hit、block.break、block.place、entity.death 记录 Forge 回调和当时的取消状态。另有 item.pickup、item.craft、item.smelt、menu.open、menu.close。要确认最终结果可再用 mcplay 读取对应对象。
