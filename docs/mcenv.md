# mcenv

## 只读检查本地实例

~~~sh
mcenv inspect -C "$MC_PACK"
mcenv inspect --from ./release.mrpack
mcenv mods --id create --id flywheel
mcenv mods --text sodium --all --details
mcenv mods --jar "$MC_PACK/mods/example.jar"
mcenv mods --deps create --optional
mcenv mods --why create --tree
mcenv mods --issues
mcenv mods --diff "$OTHER" --id sodium --id indium
~~~

默认目录来自 MC_PACK，也可传 -C 实例目录或 mods 目录。inspect 汇总启动器和清单里的游戏、加载器、版本及来源。mods 在本机读取 mods/*.jar 及 .jar.disabled 的声明，默认每页 50 行，下一页传 --offset 和 nextOffset 的值。--all 将禁用文件加入列表。--jar 既可接收绝对路径，也可直接使用列表中的相对 file，单独给出摘要、声明、链接及 Maven 源码候选，平台匹配用 [mcget match](mcget.md)。

--deps 查该模组依赖谁，--why 查谁声明依赖它。kind 区分必需、冲突及可选关系。--tree 按深度遍历，环路只展开一次。--issues 汇总直接声明的重复 ID、缺失、版本不符、冲突与无法判定的范围。--diff 从当前目录到目标目录比较参与依赖解析的 ID、版本及文件名，未比较字节。--diff 配合 --top-level 只比较直接安装的 ID。两者均按所选端排除禁用文件。--details 展开名称、别名、内嵌 ID 和 bundlePaths。内嵌项只参与提供者匹配，Quilt 专属声明仅读 ID。coverage 和 issues 说明元数据缺口。--diff 和 --issues 可以用 --id 或 --text 缩小范围。别名来源标为 aliasOf。--deps 会显式解析到唯一提供方，--why 查询提供方时也包含指向唯一别名的声明。只读清点允许字符串中未转义的换行和制表，并返回 nonstandard_json 和定位，安装检查仍严格解析。加载器还会做额外选择和兼容处理，实际加载情况需向目标 Host 查询。

按目标加载器选择清单。Forge 读取 META-INF/mods.toml，NeoForge 优先读取 META-INF/neoforge.mods.toml。即使外层没有模组 ID，也会跟随 JarJar 清单和 Fabric 的 jars 列表。每个顶层 JAR 最多跟随 3 层、512 个内嵌文件，累计解压上限 64 MiB。found 中的 file 和 via 可拼成 file!/via 交给 mcrg。若内嵌清单损坏或超限，未找到的依赖记为 unknown 并给出 incomplete_bundle。

在 --issues 结果里，ok 表示查询成功。读 dependencyCheck.status 判断整份筛选结果。有冲突、缺失、重复或范围不符时为 findings，仅有无法判定项时为 unverified，未发现问题时为 clear。counts 涵盖全部页。rows 是依赖发现，issues 是文件读取问题。Forge 系列声明经过范围归一化时保留 rawRange。rangeKind 为 substitution 表示代入归档的 Implementation-Version，recommendation 表示未按严格等号比较，unrecognized 表示无法确认加载器如何解释，状态为 unknown。

## 在独立目录准备测试环境

```sh
mcenv client init -C "$LAB" --from "$CLIENT" --copy mods --copy kubejs
mcenv client plan -C "$LAB" --memory 4G --resolution 1440x900 --save --check
mcenv host -C "$LAB" --install
mcenv client plan -C "$LAB" --world Test --bench --details
```

使用官方 NeoForge 1.21.1 配置时，`$CLIENT` 可以指向共享目录下的 `versions/neoforge-21.1.251`。继承版本的启动参数保留子配置名称，BootstrapLauncher 排除列表取实际客户端 JAR 的文件名。`--check` 只让 JVM 检查参数，不启动加载器或插件。

`--from` 复用已安装客户端的版本、库和资源索引。只复制指定的内容目录，不复制账号和存档。也可使用 `--root "$SHARED" --version ID`。从零准备现代原版可用 `mcenv client init --mc 1.20.1 -C "$LAB"`，会下载库、客户端与资产。老式 natives 提取和只有 Prism 组件表的启动方式未支持。配置保存在实例外，新实例的共享路径和版本存在 `.mcenv.json`。

`client plan` 适用于可信客户端，`--check` 用 JVM dry run 检查参数，游戏主方法不会执行。可用 `--java PATH`、`--jvm=-Dkey=value`、`--game-arg=--fullscreen`。加入本地专服用 `--join-local DIR`，可再限定 `--server-run-id`。使用 `--join HOST:PORT` 或 `--world 存档目录名` 也可以。`plan --save` 只保存 Java、堆、JVM 选项和分辨率，`--ignore-saved` 忽略已保存值。

`client start` 和 `client restart` 在 POSIX 上由可信登录程序经标准输入提供单个会话 JSON。需要 name、uuid、accessToken 和版本要求的 clientId、xuid。请用管道传递，不要放到命令行、文件或聊天里。只启动受信任的包。工具不读取登录器账号库。使用 Java 匿名参数管道，进程记录里不保存启动数组。原始 stdout、stderr 可能含有隐私信息。

`--bench` 会请求已安装的 Host 建立新的私有会话，`--wait 120` 等待其套接字可用。未加 `--bench` 的客户端仅报告进程已启动。游戏是否已进入可操作的世界要再查 Host。`mcenv session -C "$LAB"` 返回本轮的 session 目录。按需传给其他工具的 `--session` 或设置 `MCBENCH_DIR`。

`mcenv host` 显示目标平台、可选扩展和托管文件。单独带 `--extension NAME` 可以只读检查所选构建的模组版本要求。`--install` 只添加缺失文件，`--upgrade`、`--uninstall` 只处理已托管且未更改的文件。`--rollback` 恢复上一次变更或中断的事务。见 [Host 安装、升级与恢复](host.md#安装升级与恢复)。

客户端和专服的 plan、start、restart 支持 `--bench --plugins [DIR]`。仅在可信开发环境使用。Node.js 模块以当前用户的权限运行，Host 可以调用模块指定的游戏访问器。需要启动期类变换时显式加 `--startup-plugins`。默认使用实例的 `.mcbench/plugins`，指定路径时相对当前工作目录解析，允许源码和副本分离。此项不会随 `--save` 保存，`--check` 会排除启动组件，实际加载状态见 [项目插件](plugins.md)。

```sh
mcenv client plan -C "$LAB" --bench --plugins --check
mcenv server plan -C "$SERVER" --bench --plugins "$PROJECT/.mcbench/plugins" --check
```

安装 Host 时按启用的模组 ID 定位，改名的同一构建会复用。发现重复 ID、同 ID 的不同内容、缺少扩展要求的模组或明确的版本冲突会在写入前停止。版本后缀等无法静态比较时，返回 notices 并允许安装。用目标加载器实际启动、检查本轮诊断，再向 Host 查询已加载内容。单独的 --check 不执行加载器。

## 专用服务端

```sh
mcenv server install -C "$SERVER" --from "$CLIENT"
mcenv server init -C "$SERVER" --port 25571 --world Test
mcenv server config -C "$SERVER" --set view-distance=6 --apply
mcenv server plan -C "$SERVER" --memory 4G --check
```

也可指定 `--mc 1.20.1` 或加 `--loader forge --loader-version 47.4.20`。支持原版、Forge、NeoForge、Fabric，后面三种运行官方安装器。不会自动复制客户端模组。初始配置绑定回环地址，保留 EULA 状态。仅已接受协议的服务器能启动。多入口用 `--jar` 或 `--args-file` 选择。`server config` 不加 `--apply` 只给出差异。

```sh
mcenv server start -C "$SERVER" --wait 180
mcenv list
mcenv server command -C "$SERVER" --run-id "$RUN" list
mcenv server status -C "$SERVER"
mcenv server stop -C "$SERVER" --run-id "$RUN"
```

`server command` 只向自己托管的专服标准输入发送一行，`sent` 表示送达。需要游戏内命令结果时用 mcctl。客户端也支持 status、wait、stop 和 restart。stop 与 restart 必须指定 runId，避免操作被替换的进程。restart 使用本次参数与保存的偏好，须重新指定目标和临时参数。客户端停止用 SIGTERM，专服发送 stop。默认等待退出 60 秒，超时不强杀。

`list --all` 还列出每个目录最后一次已退出的记录。状态与运行目录在同一份 `MCTOOLS_CACHE` 下，进程运行时请保留。

## 获取本轮报错

~~~sh
mcenv diagnose -C "$LAB"
mcenv diagnose -C "$LAB" --run-id "$RUN" --source stderr
mcenv diagnose -C "$LAB" --run-id "$RUN" --source logs/latest.log --full
mcenv diagnose -C "$OTHER" --local --source logs/latest.log
~~~

启动、等待、重启和停止遇到进程失败时，读 error.current.diagnostic。查询失败状态时直接读 diagnostic。每个 source 的 blocks 保留起始行和连续正文，标准错误、崩溃报告和 JVM 致命错误文件保留全文。其他流默认按错误标记和后续堆栈分段。同一文件内仅首行时间戳有差异的重复正文只展开一次，repeats 的每项保留后续出现的行号与原始时间前缀。不同的堆栈分别保留。--full 保留原有时间顺序和全部重复内容。需要排查没有常见错误标记的内容时用 --full 读取所有行。大型正文超出内联预算会给出 inline=false 及脱敏全文的 file，可从 firstLine 指向的首个相关行开始读取。大日志逐行处理。托管进程启动前对已有日志分块计算摘要，只有旧内容完整保留在开头且文件身份一致时才跳过追加前的内容。截断重写且旧内容有变化时从文件开头保留，退出后直接复用本轮脱敏副本。若原文件存在且无法确认追加边界，来源会标记 mayIncludeEarlier，提示其中可能包含此前的行。complete 说明取证是否完整，行的归属还需看这个标记。出错的 JVM 参数预检、服务端初始化和安装器返回 error.diagnostic。

托管进程只纳入本轮 stdout、stderr 和实例 logs 下第一、二层 .log、crash-reports 下 .txt 与 hs_err_pid 日志的新增内容。startByte 表示从原文件哪个字节开始，行号相对本轮起点。退出时在缓存里保留脱敏副本，下一次启动后仍可按 runId 读取。自动脱敏按已知凭据模式处理，自定义模组可能会输出其他敏感信息，分享前请检查。原始 stdout、stderr 文件请保留在本机。

--local 显式查看非托管实例，默认纳入当前日志及各类最新崩溃文件。各文件可能属于不同轮次，结果标记为 local-files。--source 接受输出里列出的来源名，不能传任意路径。SDK 用 mcenv.diagnose({runId, full:true})。

## 虚拟输入启动

```sh
node scripts/deps.mjs --fetch
# 从源码构建时还需运行 node scripts/host.mjs --virtual
mcenv client plan -C "$LAB" --bench --virtual --check
```

启动时同样传 `--bench --virtual`。此模式下未指定加入服务器时会传入 `--disableMultiplayer`，以便在进入本地世界前使用 `mcplay screen`。启动组件从本仓库的 build 目录读取 mcbench-input.jar、mcbench-device.jar 与 deps/asm-9.7.1.jar，保留三者的相对位置。--check 只核对文件并试运行未加载启动组件的 JVM 参数，排除项会在 check.excluded 中列出。用 `node scripts/test-input.mjs` 单独检验本机 LWJGL 输入边界。见 [mcplay](mcplay.md)。

