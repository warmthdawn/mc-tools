# mcctl

```sh
mcctl command "time query daytime"
mcctl command "data get entity @s Health" --as player
mcctl reload data
mcctl reload resources
mcctl status
mcctl pause --seconds 60
mcctl step --ticks 10 --lease "$LEASE"
mcctl resume --lease "$LEASE"
```

命令使用服务端控制台权限。仅在可信的开发副本中运行。集成服可以传 `--as player` 使用本地玩家权限和位置。原样返回命令值和捕获的文字反馈。返回值 0 的含义取决于命令。

**目前不支持世界加速。** `step` 只控制暂停后放行多少个正常服务器 tick。以 20 TPS 连续运行时，`step --ticks 200` 约需 10 秒。服务器卡顿时会更久。等待机器加工时保持世界运行，用 [mcplay inspect](mcplay.md#方块与机器) 检查输出槽，并给等待设上限。

data 重载服务端已选数据包，resources 重载客户端资源。等待游戏返回的异步任务完成。hostReload 是经本 Host 完成的重载次数，verified 初始为 false。由调用方用 mcquery 和 mcplay 确认目标内容。旧引用会失效。只在明确知道脚本框架提供何种命令时调用该命令。注册阶段的变更按需经 mcenv 重启实例。

暂停控制 `ServerLevel.tick` 的执行，所有维度每次共同推进一刻。客户端、连接、控制台和部分模组任务继续运行。游戏自身的暂停保持独立。首次 tick 前 status 里的 available 为 false。pause 返回 lease，其他脚本不能接管。续期时传原 lease。有效时间 1 到 600 秒，默认 60 秒。每次 step 允许 1 到 200 刻。返回 advanced 后仍保持暂停，直至手动 resume 或超时。SDK 提供 `ctl.withPaused(async ({step}) => { await step(10) })`，退出回调时尝试释放自己申请的暂停。
