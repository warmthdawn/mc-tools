# 连接 MC Bench Host

查实际配方、操作界面、订阅事件或重载数据需要 Host。只查本地文件和模组依赖时可以直接用 [mcrg](mcrg.md) 和 [mcenv](mcenv.md)。

| 开发实例 | Java | 发行包内的 Host |
| --- | --- | --- |
| Minecraft 1.20.1 · Forge 47.x | JDK 17 | `build/mcbench.jar` |
| Minecraft 1.21.1 · NeoForge 21.1.x | JDK 21 | `build/mcbench-neoforge-1.21.1.jar` |

## 连接游戏

以下命令假设已经[解压工具](release.md)，并且 `MC_PACK` 指向关闭的开发副本。需要新建副本时用 [mcenv client init](mcenv.md#准备开发副本)。

```sh
mcenv host
```

先看 `target` 和 `supported`。为 true 时执行安装。false 表示平台或版本不匹配，null 表示缺少可比较的加载器版本，按 `loaderRange` 与启动器配置核对。安装命令自动选择一份 Host 放进 `mods/`。

```sh
mcenv host --install
```

### 用现有启动器

1. 在终端生成一个新的会话路径，保留这个终端。

   ```sh
   export MCBENCH_DIR="$(mktemp -d /tmp/mcb.XXXXXXXX)/session"
   printf '%s\n' "-Dmcbench.dir=$MCBENCH_DIR"
   ```

2. 把打印出来的整行加入这个实例的 **JVM 参数**。用启动器进入单人世界，保持局域网联机关闭。
3. 回到同一个终端运行下面的查询。

   ```sh
   mcquery session
   mcquery server recipe --output minecraft:crafting_table --limit 3
   ```

每次重新启动都生成新路径并替换原参数。Host 自行创建末级目录，预先创建 `session/` 会导致启动失败。用完后移除启动参数。

### 用 mcenv 启动

需要虚拟输入或项目插件时，按 [mcenv 的启动步骤](mcenv.md#启动客户端)传入 `--bench`，按需加 `--virtual` 或 `--plugins`。mcenv 自动生成会话目录。启动后可用以下命令连接，示例用 jq 读取 JSON。

```sh
MCBENCH_DIR="$(mcenv session | jq -er '.session')"
export MCBENCH_DIR
mcquery session
```

### 判断是否连对

核对 `directory`、`pid`、`minecraft`、`loaderVersion` 和 `hostVersion`。切换实例时更新 `MCBENCH_DIR`，单条命令也可以传 `--session DIR`。

| 现象 | 下一步 |
| --- | --- |
| `mode: client` | 还在客户端菜单。进入单人世界后再查服务端配方 |
| `mode: integrated` | 已进入本地单人世界。查 `operations` 确认能执行哪些操作 |
| `mode: dedicated` | 连接的是专服。界面和输入需要另连客户端 |
| `host_unavailable` | 检查本轮目录下是否有 `game.sock`。在日志搜索 `[mcbench] listening in` 或 `Host disabled` |
| `private_session_required` | 用启动游戏的同一系统账号连接，使用 Host 创建的私有目录 |
| `no_local_world` / `not_private_singleplayer` | 进入本地单人世界并关闭局域网开放。远程服的服务端数据需连接该服的 Host |

Host 通过本机 Unix 套接字提供控制能力。只在开发副本启用，不把 Host 和开发扩展发给玩家。

## Forge 1.20.1 通用扩展

基础 Host 能查游戏注册表、标签和服务端配方。需要下表功能才选装对应扩展。NeoForge 1.21.1 可使用[项目插件](plugins.md)。

| 参数 | 端 | 0.2.0-rc.2 要求的模组版本 | 增加的能力 |
| --- | --- | --- | --- |
| `kubejs` | 两端 | kubejs `[2001.6.5,2001.7)`、rhino `[2001.2.2-build.1,2001.3)`、architectury `[9.1.12,)` | 事件、成员、配方构造器和脚本检查 |
| `crt` | 两端 | crafttweaker `[14,15)` | ZenScript、加载器、括号表达式与类成员 |
| `jei` | 客户端 | jei `[15.20.0.130,16)` | 查看器配方，可选隐藏条目 |
| `emi` | 客户端 | emi `[1.1,1.2)` | 查看器的输入、产物和分类 |
| `create` | 两端 | create `6.0.8` | 加工配方、概率副产物、流体和客户端 HUD |
| `ftbquests` | 客户端 | ftbquests `2001.4.22`、ftblibrary `2001.2.13` | 任务页、目标、依赖、奖励和进度 |
| `ldlib` | 客户端 | ldlib `1.0.33.b` | 自绘控件、槽位、储罐和进度条 |
| `gtceu` | 两端 | gtceu `1.4.4`、ldlib `1.0.33.b` | 物品和流体配方、客户端探矿地图 |

`[a,b)` 包含 a，排除 b。单个版本号要求精确匹配。下面以 JEI 为例。

```sh
mcenv host --extension jei
mcenv host --install --extension jei
```

第一条只检查。先读 `extensionTargets.jei.targetMatches`，再比较 `mods` 里的 `requires`、`found` 和 `status`。第二条只安装工具扩展，缺少 JEI 时需先准备对应模组。重启后看 `mcquery session` 的 `operations`、`scripts`、`screenReaders` 和 `recipeReaders`。

## 安装、升级与恢复

先关闭实例。使用同一实例路径和同一 `MCTOOLS_CACHE`，备份与托管记录按实例绝对路径存放。

| 目的 | 命令 | 影响 |
| --- | --- | --- |
| 查看状态 | `mcenv host` | `installed` 列已发现文件，`managed` 列工具可管理文件 |
| 安装 | `mcenv host --install` | 只补缺失文件，保留手工安装的相同构建 |
| 升级 | `mcenv host --upgrade` | 用当前工具版本替换托管的 Host 和已选扩展 |
| 回退 | `mcenv host --rollback` | 恢复上一次变更前的整组文件，或撤销中断的变更 |
| 卸载 | `mcenv host --uninstall` | 只移除摘要未改变的托管文件 |

`interrupted: true` 时先回退。出现 `host_file_conflict`，按返回路径备份并检查手工修改。出现 `duplicate_mod_id`，按模组 ID 只保留一份。改名不会改变模组 ID。

## 从源码构建

使用 Git 源码时，从仓库根目录执行。已有发行包的用户可跳过本节。准备 Forge 1.20.1 共享游戏库，`MC_HOME` 指向包含 `libraries/` 的目录。以下用 JDK 17 构建基础 Host、启动变换和虚拟输入组件。

```sh
node scripts/deps.mjs --fetch
node scripts/host.mjs --forge 47.4.20 --virtual
```

编译可选扩展时追加 `--pack "$MC_PACK" --extension jei` 等参数。构建从实例的 `mods/` 查找已启用的模组，精确版本由该次构建写入 JAR。需要全部构建时见[发行流程](release.md#从源码制作发行包)。

NeoForge 使用 JDK 21 和 Gradle 9.2.1。生成共享源码需要 Forge 1.20.1 映射，使用上面的 `MC_HOME` 或改传 `--mappings members.tsv`。

```sh
node scripts/neoforge.mjs --mc-home "$MC_HOME"
```
