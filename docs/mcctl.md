# mcctl

使用[已连接的 Host](host.md#连接游戏)控制开发实例。在同一世界中，暂停和加速共用一个控制权标识 `lease`。命令立即返回，控制期间仍可使用 [mcplay](mcplay.md) 观察或操作。

## 持续加速

要让整个世界以 4 倍目标速度运行 45 秒，在同一个终端执行以下命令。示例用 jq 保存本次返回的 `lease`。

```sh
LEASE="$(mcctl speed 4 --seconds 45 | jq -er '.lease')"
mcctl status
```

查看 `speed.worldTps` 确认实际速度。要改成 2 倍并重新计时，用 `mcctl speed 2 --seconds 30 --lease "$LEASE"`。要提前恢复，用 `mcctl resume --lease "$LEASE"`。倍率为 2–32 的整数，有效期为现实时间 1–600 秒，默认 60 秒。到期自动恢复正常速度。游戏自身的暂停仍然有效。

### 只加速一台机器

先用 [mcplay at](mcplay.md#方块与机器) 核对方块坐标。结束之前的控制后，再运行下面的命令。

```sh
mcctl speed 4 --center '[3,64,5]' --radius 0 --seconds 30
```

- 半径 0 只选中心格。半径 1–32 表示沿三个轴各延伸相应格数的立方体。范围必须已加载。集成服默认玩家所在维度，专服默认主世界，可传 `--dimension`。
- 修改倍率或续期要再次传入范围和 `--lease`，省略范围会切换到全局。
- 只增加该区域方块实体的更新次数。世界时间、玩家、随机刻和计划刻保持原速。跨边界的物品、能量和流体传输仍会影响区外。
- `speed.region.extraCalls` 是额外调用数。机器可能依赖现实时间或其他调度器，进度要读实际库存或 `mcplay screen --kind progress`。需要整条生产线同步运行时选全局加速。
- 区域内回调看到递增的游戏刻。将绝对时间写入存档的机器可能延迟恢复，请使用开发副本。单轮目标超过 512 个、耗时超限或发生异常时，查 `lastSpeed.reason`。

脚本可用 `host.ctl.withSpeed({rate:4, center:[3,64,5], radius:0}, run)`，回调返回或抛错时会尝试释放控制。连接方法见 [SDK](sdk.md)。

## 暂停和逐刻推进

```sh
LEASE="$(mcctl pause --seconds 60 | jq -er '.lease')"
mcctl step --ticks 10 --lease "$LEASE"
mcctl resume --lease "$LEASE"
```

暂停控制所有维度的世界更新。客户端、连接、控制台和部分模组任务仍然运行。首次世界更新前 `mcctl status` 的 `available` 为 false。每次 `step` 可推进 1–200 刻，检查 `advanced`。推进完成后仍保持暂停，直到恢复或超时。

## 重载和执行命令

| 改了什么 | 命令 | 之后检查 |
| --- | --- | --- |
| 已选数据包 | `mcctl reload data` | 用 `mcquery server recipe --id "$ID" --details` 回读改动 |
| 新增整个数据包 | `mcctl command "reload"` | 等异步重载完成，再查 `mcquery server packs` 确认启用状态 |
| 客户端资源 | `mcctl reload resources` | 用 `mcquery client resource --id "$ID"` 查看选中的来源 |
| 项目插件 | `mcctl reload plugins` | 读 `completed`、`plugins.error` 和 `plugins.restartRequired`，见[插件诊断](plugins.md#重载与诊断) |

成功重载后重新获取引用和游标。`hostReload` 只统计经 Host 完成的重载。`verified: false` 表示还需查询目标内容。

`mcctl command "time query daytime"` 默认使用服务端控制台权限。集成服可以传 `--as player`，例如 `mcctl command "data get entity @s Health" --as player`。返回命令值和捕获的反馈文本，如何解释返回值取决于具体命令。
