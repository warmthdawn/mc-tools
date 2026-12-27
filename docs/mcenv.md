# mcenv

用 `-C DIR` 指定实例。省略时读取 `MC_PACK`，未设置则使用当前目录。下文默认 `MC_PACK` 已指向要操作的副本。

## 查本地模组

```sh
mcenv inspect
mcenv mods --issues
```

先核对 `target` 的游戏版本、加载器和端。`mods --issues` 的 `ok` 只表示查询成功，检查结果看 `dependencyCheck.status`。

| 状态 | 处理方式 |
| --- | --- |
| `findings` | 在 `rows` 找 `from`、`to`、`range` 和 `file`，处理缺失、冲突、重复 ID 或版本不符 |
| `unverified` | 看 `issues` 和 `coverage`。归档读不全或版本规则无法解析时，启动副本确认 |
| `clear` | 所选范围内未发现声明冲突。仍然启动失败时直接[取本轮报错](#获取本轮报错) |

例如报错称某模组缺少依赖，先确定谁依赖它，再检查它是否被禁用或装错版本。

```sh
mcenv mods --why jei --tree
mcenv mods --id jei --all --details
mcenv mods --deps jei --optional
```

| 需求 | 命令 |
| --- | --- |
| 查模组自身的依赖 | `mcenv mods --deps create` |
| 查依赖某个模组的上游 | `mcenv mods --why create` |
| 读单个归档的摘要、声明和项目链接 | `mcenv mods --jar "$FILE"`，FILE 取上一步的 `file` |
| 比较两个实例的 ID、版本和文件名 | `mcenv mods --diff "$OTHER"`，只比较直接安装的 ID 加 `--top-level` |
| 从清单查目标环境 | `mcenv inspect --from ./release.mrpack` |
| 核实本次实际加载的版本 | 已连接 Host 后执行 `mcquery server mods --id create` |

默认每页 50 条，有 `nextOffset` 时带 `--offset` 续查。`--all` 包含禁用文件。内嵌依赖在 `found` 中列出 `file` 和 `via`，可用 [mcrg](mcrg.md) 读取 `外层.jar!/内层.jar!/路径`。

## 准备开发副本

`CLIENT` 指已装好加载器的版本目录，例如 `.minecraft/versions/neoforge-21.1.251`。`LAB` 选原实例之外的新目录。下面只复制模组，需要配置、脚本或资源包时，按原目录实际存在的内容追加 `--copy config`、`--copy kubejs`、`--copy scripts` 等。

```sh
mcenv client init --from "$CLIENT" -C "$LAB" --copy mods
export MC_PACK="$LAB"
mcenv inspect
mcenv client plan --memory 4G --resolution 1440x900 --check --save
```

副本的 `.mcenv.json` 引用原有游戏库，不复制账号与存档。若只有共享游戏目录和版本 ID，改用 `--root "$MC_HOME" --version "$VERSION"`。从零下载现代原版可用 `mcenv client init -C "$LAB" --mc 1.20.1`，加载器需要另行准备。仅有 Prism 组件表和需要旧式 natives 解压的客户端无法直接启动。

`plan --check` 检查启动文件和 JVM 参数，不执行加载器、Java Agent 或插件。`--save` 保存 Java、堆、JVM 参数和分辨率。临时忽略保存值用 `--ignore-saved`。

## 启动客户端

已有启动器、没有独立登录程序时，用[启动器连接 Host](host.md#用现有启动器)。以下流程用于通过 mcenv 托管进程。

1. 按[连接游戏](host.md#连接游戏)安装 Host。
2. 准备可向标准输出写入单个会话 JSON 的可信登录程序。下例中的 `LOGIN_PROGRAM` 是该程序的路径，由你提供。必需字段为 `name`、`uuid`、`accessToken`，部分版本还要求 `clientId`、`xuid`。请通过管道传递，避免把登录信息写入命令历史。
3. 启动后保留返回的 `runId`。用 `mcenv session` 返回的 `session` 设置 `MCBENCH_DIR`，下面用 jq 提取。

```sh
"$LOGIN_PROGRAM" | mcenv client start --bench --wait 180
MCBENCH_DIR="$(mcenv session | jq -er '.session')"
export MCBENCH_DIR
mcquery session
```

| 目的 | 为 `plan`、`start` 或 `restart` 追加的选项 |
| --- | --- |
| 进入已有单人存档 | `--world "存档目录名"` |
| 选择 Java 或调整内存 | `--java "$JDK21" --memory 6G` |
| 加入本机托管专服 | `--join-local "$SERVER" --server-run-id "$RUN"` |
| 加载项目读取器 | `--bench --plugins`，或 `--bench --plugins "$PROJECT/.mcbench/plugins"` |
| 操作标题页或发送按键 | `--bench --virtual` |

需要的开关在每轮启动都要传入。`--wait` 超时时先查 `mcenv client status`，进程可能仍在加载。切换存档或进程后重新获取界面、槽位和方块引用。

### 虚拟输入启动

从工具目录执行 `node scripts/deps.mjs --fetch`。把下面的 `start` 当作上面启动命令的替代选项。在本地单人模式中，未指定服务器时会自动禁用多人游戏。

```sh
mcenv client plan --bench --virtual --check
"$LOGIN_PROGRAM" | mcenv client start --bench --virtual --wait 180
```

连接后确认 `mcquery session` 的 `virtual` 为 true，再用 [mcplay](mcplay.md#独立测试客户端的虚拟输入) 发送按键。要运行本地代码，请先检查[项目插件的权限和适用版本](plugins.md)。

## 专用服务端

用空目录安装与客户端相同的游戏和加载器。也可以把 `--from "$CLIENT"` 换成 `--mc 1.20.1 --loader forge --loader-version 47.4.20`。安装不会复制客户端模组。

```sh
mcenv server install -C "$SERVER" --from "$CLIENT"
mcenv server init -C "$SERVER" --port 25571 --world Test
mcenv server config -C "$SERVER" --set view-distance=6 --apply
mcenv server plan -C "$SERVER" --check
```

初始配置绑定回环地址。需要审阅配置差异时去掉 `--apply`。仅在服务器已接受 EULA 后启动。若需要运行时查询，先确认平台受支持，执行 `mcenv host -C "$SERVER" --install`，启动时加 `--bench`。

```sh
mcenv server start -C "$SERVER" --wait 180
mcenv server status -C "$SERVER"
```

用启动结果中的 `runId` 设置 `RUN`。发送控制台命令不加斜杠，`sent` 表示已送到标准输入。要读游戏返回的结果请用 [mcctl](mcctl.md)。

```sh
mcenv server command -C "$SERVER" --run-id "$RUN" list
mcenv server stop -C "$SERVER" --run-id "$RUN"
```

客户端同样支持 `status`、`wait`、`stop` 和 `restart`。停止、重启都要传本轮 `--run-id`。客户端重启还要重新提供登录会话。`mcenv list --all` 可找回每个目录最近一次运行的 ID。

## 获取本轮报错

| 场景 | 命令 |
| --- | --- |
| 最近一次托管启动失败 | `mcenv diagnose` |
| 指定运行的完整标准错误 | `mcenv diagnose --run-id "$RUN" --source stderr` |
| 保留非错误行和重复堆栈 | `mcenv diagnose --run-id "$RUN" --source logs/latest.log --full` |
| 由其他启动器启动的副本 | `mcenv diagnose --local`，从返回的来源名中选择 `--source` |

从 `diagnostic.sources` 读取各来源的 `blocks` 和行号。重复内容默认折叠到 `repeats`。若 `inline` 为 false，打开 `file` 指向的脱敏全文，从 `firstLine` 开始读。`complete` 为 false 时查看 `issues`，`mayIncludeEarlier` 表示文件可能包含前一次运行的日志。`--local` 模式下不同文件可能来自不同启动。

启动或等待失败还可直接读 `error.current.diagnostic`。JVM 预检、服务端初始化和安装器失败的诊断在 `error.diagnostic`。分享日志前检查自定义模组输出的账号或令牌。
