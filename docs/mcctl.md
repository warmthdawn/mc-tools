# mcctl

```sh
mcctl command "time query daytime"
mcctl command "data get entity @s Health" --as player
mcctl reload data
mcctl reload resources
mcctl reload plugins
mcctl status
mcctl pause --seconds 60
mcctl step --ticks 10 --lease "$LEASE"
mcctl resume --lease "$LEASE"
```

命令使用服务端控制台权限。仅在可信的开发副本中运行。集成服可以传 `--as player` 使用本地玩家权限和位置。原样返回命令值和捕获的文字反馈。返回值 0 的含义取决于命令。

## 持续加速

`speed` 启用倍率后立即返回。世界继续运行，可以同时用 `mcplay` 操作或检查产物。倍率是 2 到 32 的整数，`seconds` 是现实时间的租约上限，默认 60 秒，最长 600 秒。把返回的 `lease` 保存在脚本中。调整、续期或恢复时带上它，租约到期自动恢复 1 倍。暂停与加速共用一个租约。

```sh
mcctl speed 4 --seconds 45
mcctl status
mcctl speed 2 --seconds 30 --lease "$LEASE"
mcctl resume --lease "$LEASE"
```

- **整个世界**  缩短服务端两刻之间的等待，保留正常的服务器更新流程。4 倍的目标是 80 TPS，实际取决于负载。用 `speed.worldTps` 看实测速度。游戏本身暂停时仍会暂停。
- **指定区域**  同时给出 `--center '[x,y,z]'` 和 `--radius N`，选择沿三轴各延伸 N 格、包含边界的立方体。0 只选中心一格，最大 32。调整倍率时再次带上范围，省略范围会切换到全局。集成服默认玩家所在维度，独立服默认主世界，可指定 `--dimension`。范围未完整加载会报错。
- 区域内仅对游戏当刻实际选择的方块实体增加更新轮次，保留遍历顺序，跳过被移除、替换或停止更新的目标。世界时间、玩家、随机刻、计划刻和区外机器维持原速。相邻的物品、能量和流体传输仍会影响区外。单轮目标超过 512 个、额外更新超过时间预算或发生异常时，自动停下并在 `lastSpeed.reason` 中说明原因。
- `speed.region.extraCalls` 统计实际调用次数。某些模组按现实时间或另一个调度器工作，请用 [mcplay inspect](mcplay.md#方块与机器) 或 `mcplay screen --kind progress` 核对实际进度。整合包独有的限速逻辑可用[启动脚本](plugins.md#启动期变换)适配。Host 提供 `RegionClock.accelerated(level,pos)` 和 `RegionClock.interval(normal,level,pos)`。后者仅在对应位置当前正被加速时返回 0。
- 区域内的更新回调临时看到递增的游戏刻，离开回调就恢复真实游戏时间。把绝对时间写入存档的机器可能因此延迟，依赖全局事件的机器也可能保持原速。请在开发副本中使用。优先选择全局加速来验证完整的机器网络。

```sh
mcctl speed 4 --center '[3,64,5]' --radius 0 --seconds 30
mcctl resume --lease "$LEASE"
```

脚本可使用 `withSpeed`，正常返回和抛错都会尝试释放租约。下面等待输出槽变化，最多等待 15 秒。请按当前机器的槽位和物品 ID 调整条件。

```js
await host.ctl.withSpeed({rate: 4, center: [3,64,5], radius: 0, seconds: 30}, async () => {
  const until = Date.now() + 15000
  do {
    const menu = await host.play.menu()
    if (menu.slots.some(s => s.index === 2 && s.item === 'minecraft:glass')) return
    await new Promise(resolve => setTimeout(resolve, 250))
  } while (Date.now() < until)
  throw new Error('等待产物超时')
})
```

## 重载和暂停

`plugins` 重读本次启动选定的项目目录。成功后重新取引用。注册失败时保留原读取器，返回 `completed: false` 和 `plugins.error`，CLI 退出 1。启动文件发生变化时 `plugins.restartRequired` 为 true，需要重启。详见[项目插件](plugins.md)。

`data` 重载服务端已选数据包，`resources` 重载客户端资源。新建整个数据包后，先用 `mcquery server packs` 核对是否已启用。按需用 `mcctl command "reload"` 重新发现数据包，再回读目标配方。该命令仅报告提交结果。等待游戏返回的异步任务完成。hostReload 是经本 Host 完成的重载次数，verified 初始为 false。由调用方用 mcquery 和 mcplay 确认目标内容。旧引用会失效。只在明确知道脚本框架提供何种命令时调用该命令。注册阶段的变更按需经 mcenv 重启实例。

暂停控制 `ServerLevel.tick` 的执行，所有维度每次共同推进一刻。客户端、连接、控制台和部分模组任务继续运行。游戏自身的暂停保持独立。首次 tick 前 status 里的 available 为 false。pause 返回 lease，其他脚本不能接管。续期时传原 lease。有效时间 1 到 600 秒，默认 60 秒。每次 step 允许 1 到 200 刻。返回 advanced 后仍保持暂停，直至手动 resume 或超时。SDK 提供 `ctl.withPaused(async ({step}) => { await step(10) })`，退出回调时尝试释放自己申请的暂停。
