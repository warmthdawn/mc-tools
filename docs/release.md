# 安装和发布

## 使用候选包

从 [GitHub Releases](https://github.com/warmthdawn/mc-tools/releases) 的 Assets 下载同一版本的 `mc-tools-版本号.zip` 和 `.zip.sha256`，放在同一目录。GitHub 自动生成的 Source code 压缩包只含源码，使用预构建 Host 请选带 `mc-tools-` 前缀的发行包。下面使用 macOS 和 Linux 的 POSIX shell。命令中的版本号与本次候选包一致。

```sh
shasum -a 256 -c mc-tools-0.2.0-rc.1.zip.sha256
unzip mc-tools-0.2.0-rc.1.zip
cd mc-tools-0.2.0-rc.1
node scripts/release.mjs --verify
export PATH="$PWD/bin:$PATH"
mcenv --version
```

Linux 也可用 `sha256sum -c`。ZIP 内 `release.json` 记录 Git 提交、版本、平台、构建时的模组版本和文件摘要，旁边的同版本 JSON 内容相同。摘要可检查传输和解压后的变化，来源可信度需单独确认。校验只覆盖清单列出的文件，保留后续生成的依赖和缓存。请从可信来源获取工具，将每个发行版解压到新的目录。

| 任务 | 运行条件 |
| --- | --- |
| 运行 11 个命令和 SDK | Node.js 24.12+，无需 npm 安装。mcenv、mcget 和自动判断实例版本需要 Python 3.11+，mcrg 使用 rg |
| 连接已有 Host | 本机 Unix 套接字。活动会话目录通过 `MCBENCH_DIR` 或 `--session` 传入 |
| 启动游戏 | 已备好的游戏实例，Forge 1.20.1 用 JDK 17，NeoForge 1.21.1 用 JDK 21，登录与服务端准备见 [mcenv](mcenv.md) |
| 普通项目插件 | 启动游戏时加 `--bench --plugins`。标准 Node 进程读取项目中的 .mjs 或 .mts，工具自带桥接层 |
| 虚拟输入、启动期插件、Java 导航与反编译 | 使用前运行一次下方的可选库准备命令。Java 工具另需完整 JDK。已有 Host 和扩展无需重编译 |

```sh
node scripts/deps.mjs --fetch
```

该命令优先复用本机游戏库、Gradle 和 Maven 缓存，未命中时通过 curl 从固定仓库下载和校验。去掉 `--fetch` 可限制为离线准备。运行时依赖保存在工具目录下的 `build/deps`，详见 [组件和来源](../NOTICE.md)。工具目录需要可写才能准备依赖。选好稳定的缓存目录，换版本时沿用，避免丢失进程记录和 Host 备份。默认使用 `$XDG_CACHE_HOME/mc-tools` 或 `$HOME/.cache/mc-tools`。

## 接入一个实例

把 MC_PACK 指向可信的开发副本，保留原实例和存档。MC_HOME 可指向启动器的共享游戏库。需要指定运行环境时设置 JAVA_HOME、MCTOOLS_PYTHON。

```sh
export MC_PACK="/path/to/development-copy"
mcenv inspect
mcenv host
mcenv host --install
mcenv client plan --bench --plugins --check
```

`plan --check` 预检启动参数。真实启动时仍需传入相同的开关，并由可信登录程序通过标准输入提供登录信息。进入游戏后运行 `mcenv session`，将返回的目录设为 MCBENCH_DIR。用 `mcquery session` 核对 minecraft、loaderVersion、hostVersion、mode 和 operations。Host 未启动或未进入世界时，按 [mcenv](mcenv.md) 定位本次运行的诊断。真实配方从 `mcquery server recipe` 查起。

安装器按平台选择一份 Host。先运行 `mcenv host` 核对 `supported`、`loaderRange` 和实例的 `target.loaderVersion`。Forge 的可选扩展安装前用 `mcenv host --extension 名称` 查目标模组与版本。针对特定项目的读取器和启动适配由该项目维护，见[项目插件](plugins.md)。插件具有本地用户权限，请审阅整个模块和依赖。工具和开发用扩展均不进入玩家的整合包。

## 升级和恢复

关闭开发实例。解压新版本并切换 PATH，沿用原实例路径和 MCTOOLS_CACHE。运行 `mcenv host` 核对 managed 和 interrupted，再执行 `mcenv host --upgrade`。需要恢复时使用 `mcenv host --rollback` 并切回相应版本的工具目录。移除已托管 Host 用 `mcenv host --uninstall`。文件摘要、未托管安装和中断恢复见 [Host](host.md#安装升级与恢复)。

## 从 Git 制作候选包

使用无未提交改动的源码和完整的开发环境，先按[构建说明](host.md#从源码构建)准备依赖。Forge 源码构建需要本地游戏库，NeoForge 构建另需 JDK 21、Gradle 和共享成员映射。第一组示例变量代表两个只读的编译输入，可以按本地环境拆成多次构建。扩展间不要求全部依赖同时出现在同一实例。

```sh
node scripts/deps.mjs --fetch
node scripts/host.mjs --virtual --pack "$PACK_A" --extension create --extension emi --extension crt --extension kubejs --extension jei
node scripts/host.mjs --virtual --pack "$PACK_B" --extension gtceu --extension ftbquests --extension ldlib
JAVA_HOME="$JDK21" node scripts/neoforge.mjs --test
node scripts/test.mjs
node scripts/test-host.mjs
node scripts/test-input.mjs
node scripts/release.mjs --out build/dist
```

版本取自 package.json。每次构建写入本机摘要记录，发布脚本检查两份 Host、八个扩展、虚拟输入和启动期组件的版本与源码摘要。更改 Host 源码后需要重新生成相关发行构建。只打包已跟踪文件与列出的工具 JAR，排除第三方库、游戏、映射、项目插件、Gradle 缓存和用户实例。产物包括 ZIP、SHA-256 文件和 JSON 清单。本地打包命令只生成文件。

## GitHub Actions

[CI 工作流](https://github.com/warmthdawn/mc-tools/actions/workflows/ci.yml) 在 main 分支推送、面向 main 的拉取请求和手动触发时执行。测试任务覆盖 CLI、SDK、插件类型、Node.js 与 Python 测试。构建任务使用独立的临时实例，在 JDK 17 上构建 Forge Host、8 个扩展及配套组件，再在 JDK 21 上构建 NeoForge Host 并运行数据测试。构建成功后，运行页面的 Artifacts 中可以下载 `mc-tools`。CI 只上传工具压缩包、校验文件和构建清单。

源码仓库中的 `.github/prepare.py` 准备 Forge 1.20.1 的库和资源索引。`.github/mods.sha256` 固定扩展编译依赖的地址和文件摘要。更新这些依赖时同时核对平台、版本及兼容性。CI 无需个人整合包、游戏账号或 CurseForge 密钥。

正式发布前在同一提交中更新 `package.json` 和 `CHANGELOG.md`，并确认 main 的检查通过。推送与版本号相符的 `v` 标签才会触发发布，例如 `v0.2.0-rc.1`。标签任务重新构建和验证压缩包，测试和构建均成功后由独立的发布任务检查标签、提交和摘要，上传三个文件到 GitHub Release。带预发布后缀的版本标记为 Pre-release。仅发布任务有仓库内容写入权限。
