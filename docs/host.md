# MC Bench Host

```sh
export MC_HOME="/path/to/.minecraft"
export MC_PACK="$MC_HOME/versions/my-pack"
node scripts/host.mjs --forge 47.4.20
node scripts/host.mjs --extension jei --extension emi --extension create
mcenv client init -C "$LAB" --from "$MC_PACK" --copy mods
mcenv host -C "$LAB" --install --extension jei
```

第一条构建命令只要本机已安装的 Forge 1.20.1 共享库和 JDK 17 或 21。第二条按需选择，以目标实例 mods 里的 JEI 15、EMI 1.1 或 Create 6.0.8 编译对应扩展。生成物在 build 下。只安装目标客户端实际需要的扩展。安装前按 JAR 内声明的模组 ID 和依赖范围检查，跳过 .disabled 文件。缺失和明确的版本冲突会在写入前中止，无法判定的范围进入 notices。重复安装相同文件会跳过，有内容冲突时保留原文件。主机也可以放在已安装 Forge 1.20.1 的独立专服测试目录。Create 扩展在服务端支持加工配方详情，客户端另外支持 HUD 和交互区域。JEI 和 EMI 扩展限客户端。不要把开发工具加入发布包。

启动时使用 mcenv 的 `--bench` 选项，或自行指定 JVM 选项 `-Dmcbench.dir=/tmp/唯一的新目录`。目录必须是绝对路径且尚不存在，使用简短路径以适应 Unix 套接字长度限制。Host 默认关闭。Unix 目录权限 0700，控制权限属于同一系统账号，避免在不受信任的共享账号环境启用。套接字不开放 TCP。客户端仅操作本地且未对外开放的单人世界，独立服务器通过自己的 Host 查询。

`mcenv session -C "$LAB"` 可以定位已托管进程的会话。将返回的 session 路径传给每个客户端的 `--session` 或设置 MCBENCH_DIR。启动就绪与世界就绪分开，`mcquery session` 查看当前操作。进程退出后不要继续使用该会话。查询对象引用由 Host 持有，在客户端换世界、玩家重建、区块卸载、方块实体被替换或引用被淘汰后需要重新取。界面令牌和槽位修订也只在当前界面有效。

协议基于 UTF-8 JSON Lines。首帧为 `{"id":1,"op":"session.open","args":{"version":1}}`，后续 id 顺序递增。请求上限 4 MiB，回复上限 24 MiB。单连接按顺序处理，最多 16 个连接，连接寿命 30 分钟。阻塞等待事件请另开连接。若错误标为 sent 或 delivery unknown，先查询实际状态再决定下一步。动作和重载不会重试。

## 脚本扩展

```sh
node scripts/host.mjs --extension kubejs --extension crt
mcenv host -C "$LAB" --install --extension kubejs --extension crt
```

按目标实例选择扩展。kubejs 对应 KubeJS Forge 2001.6.5 和 Rhino 2001.2，crt 对应 CraftTweaker Forge 14。构建使用 MC_PACK/mods 内的实际 JAR。两项扩展支持独立服务端及集成服。客户端侧查询需要客户端。
