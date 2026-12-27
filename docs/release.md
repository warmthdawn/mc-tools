# 安装与升级

## 安装发行包

从 [GitHub Releases](https://github.com/warmthdawn/mc-tools/releases) 的 Assets 下载以下两个文件，放在同一目录。GitHub 的 Source code 压缩包不含预构建 Host。

- [mc-tools-0.2.0-rc.2.zip](https://github.com/warmthdawn/mc-tools/releases/download/v0.2.0-rc.2/mc-tools-0.2.0-rc.2.zip)
- [mc-tools-0.2.0-rc.2.zip.sha256](https://github.com/warmthdawn/mc-tools/releases/download/v0.2.0-rc.2/mc-tools-0.2.0-rc.2.zip.sha256)

在下载目录运行。Linux 可将第一行替换为 `sha256sum -c mc-tools-0.2.0-rc.2.zip.sha256`。校验失败时停止解压。

```sh
shasum -a 256 -c mc-tools-0.2.0-rc.2.zip.sha256
unzip mc-tools-0.2.0-rc.2.zip
cd mc-tools-0.2.0-rc.2
node scripts/release.mjs --verify
export PATH="$PWD/bin:$PATH"
mcenv --version
```

`--verify` 校验解压后的文件和命令执行权限。最后一行应显示 `0.2.0-rc.2`。新终端要重新设置 PATH，或把工具的 `bin` 绝对路径加入 shell 配置。

| 要做的事 | 需要准备 |
| --- | --- |
| 使用命令和 SDK | Node.js 24.12+，无需 npm 安装 |
| 实例管理、下载和自动识别版本 | Python 3.11+，可用 `MCTOOLS_PYTHON` 指定解释器 |
| 搜索文件和归档 | PATH 中的 `rg` |
| [连接游戏](host.md#连接游戏) | macOS 或 Linux 上的本机 Unix 套接字。Forge 1.20.1 用 JDK 17，NeoForge 1.21.1 用 JDK 21 |
| Java 导航、反编译、虚拟输入或启动变换 | 在工具目录执行 `node scripts/deps.mjs --fetch`。Java 导航和反编译需要完整 JDK |

依赖脚本先检查本机游戏库、Gradle 和 Maven 缓存，再用 curl 补齐缺少的库并核对 SHA-256。离线时去掉 `--fetch`。普通 [Node.js 读取器](plugins.md) 无需这一步。

## 指向开发实例

```sh
export MC_PACK="/path/to/instance"
mcenv inspect
mcenv mods --issues
```

- `MC_PACK` 填包含 `mods/` 和 `config/` 的实例根目录。核对 `target.mc`、`target.loader` 和 `target.loaderVersion`。
- 自动找不到共享库时，将 `MC_HOME` 指向包含 `libraries/` 和 `versions/` 的目录。切换整合包时不要沿用另一个实例的共享库。
- 要单独保存缓存，指定实例目录之外的 `MCTOOLS_CACHE`。默认使用 `$XDG_CACHE_HOME/mc-tools` 或 `$HOME/.cache/mc-tools`。

## 升级和恢复

关闭开发实例，保留旧工具目录。在新目录解压、校验并切换 PATH，沿用原实例和缓存路径。没有安装 Host 的实例到这里即可。

1. 运行 `mcenv host`，确认 `managed` 列出了需要升级的文件。若 `interrupted` 为 true，先运行 `mcenv host --rollback`。
2. 执行 `mcenv host --upgrade`，重启实例。运行 `mcquery session` 核对 `hostVersion`。
3. 需要回退时关闭实例，运行 `mcenv host --rollback`，切回旧版 PATH。手工安装的文件见 [Host 文件冲突处理](host.md#安装升级与恢复)。

## 从源码制作发行包

仅在 [Git 仓库](https://github.com/warmthdawn/mc-tools) 根目录执行。安装 JDK 17 和 21、Gradle 9.2.1 以及上表中的命令行依赖。将 `JDK17`、`JDK21` 指向对应 JDK 的安装目录。

```sh
export JAVA_HOME="$JDK17"
node scripts/deps.mjs --fetch
python3 -EBs .github/prepare.py
export MC_HOME="$PWD/build/ci-game"
export MC_PACK="$MC_HOME/versions/1.20.1-forge-47.4.20"
node scripts/host.mjs --forge 47.4.20 --virtual --pack "$MC_PACK" \
  --extension create --extension emi --extension crt --extension kubejs \
  --extension jei --extension gtceu --extension ftbquests --extension ldlib
JAVA_HOME="$JDK21" node scripts/neoforge.mjs
node scripts/release.mjs --out build/dist
```

`.github/prepare.py` 下载游戏库和模组编译依赖。只构建基础 Host 或单个扩展见[按需构建](host.md#从源码构建)。打包需要已提交的工作树和同一版本的全套 JAR。产物在 `build/dist/`，发布流程见 [CI 工作流](https://github.com/warmthdawn/mc-tools/blob/main/.github/workflows/ci.yml)。
