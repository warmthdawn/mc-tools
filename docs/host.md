# MC Bench Host

## 版本与适用范围

运行 `mcenv inspect` 核对实例，`mcenv host` 显示目标、可选扩展和可用构建。安装用 `mcenv host --install`。同一实例只安装对应平台的一份 Host，普通 Node 插件在两个平台使用同一份接口。

| 游戏与加载器 | Host 文件 | 本地验证范围 |
| --- | --- | --- |
| 1.20.1 · Forge 47.x | build/mcbench.jar | 47.4.16 的单人世界与 47.4.20 的数据加载。可选扩展见下表 |
| 1.21.1 · NeoForge 21.1.x | build/mcbench-neoforge-1.21.1.jar | JDK 21、21.1.251 的数据加载、开发客户端与官方安装器生成的单人客户端。已验证菜单、背包、事件、全局加速、数据包配方增删替换、物品组件、Node 查询和玩家读取 |

`mcenv host` 的 `loaderRange` 来自 Host 的加载器声明。`supported` 为 true 表示游戏和加载器版本匹配，false 表示不匹配，null 表示有对应平台构建但加载器版本无法判定。已知不匹配时拒绝安装和升级。无法判定时保留 `unverified_range` 提示，启动后核对实际版本。适配范围内的每个加载器小版本未必都已实测。

NeoForge 的服务端配方位于 `data/<namespace>/recipe/`。物品的 snbt 记录数据组件变更，插件使用当前版本的真实成员名。可选 Java 扩展只在声明过的平台上提供。安装器拒绝在 NeoForge 上加载 Forge 扩展。`mcquery session` 区分当前 loader、loaderVersion、minecraft、hostVersion、已注册读取器和可调用的 operations。

## 安装、升级与恢复

先关闭测试实例，设置好 MC_PACK 和固定的 MCTOOLS_CACHE。外部启动的进程需要自行确认已结束。以下命令也可用 `-C DIR` 指定实例。

```sh
mcenv host
mcenv host --install
mcenv host --upgrade
mcenv host --rollback
mcenv host --uninstall
```

`--install` 只添加缺少的文件。同名或同 ID 的不同文件仍然会返回 host_file_conflict。内容相同的手工安装不会自动转为托管。`--upgrade` 替换这一实例由 mcenv 添加的文件，包括上次选装的扩展。`--uninstall` 只移除托管且摘要一致的文件。`--rollback` 恢复上一次发生实际变更前的整组状态，也能撤销卸载。升级和卸载都不会替换已被手动修改的文件。

备份和事务记录保存在当前工具缓存的 hosts 目录下，按实例绝对路径区分。变更途中断电或进程退出时，`mcenv host` 的 interrupted 为 true，先运行 `--rollback` 返回事务前的状态。清空缓存、迁移实例路径会丢失对应的托管记录。历史手工安装请先备份并移出旧工具文件，再安装所选构建。不要同时运行多个不同缓存的安装器。

## 从源码构建

仅为某个整合包补界面、机器或配方时，优先写[单文件项目插件](plugins.md)。Host 提供数据快照，标准 Node.js 执行插件，启动变换单独启用，项目插件由整合包项目管理。下面的构建用于准备工具本身和通用扩展。

```sh
export MC_HOME="/path/to/.minecraft"
export MC_PACK="$MC_HOME/versions/my-pack"
node scripts/deps.mjs
node scripts/host.mjs --forge 47.4.20
node scripts/host.mjs --extension jei --extension emi --extension create
mcenv client init -C "$LAB" --from "$MC_PACK" --copy mods
mcenv host -C "$LAB" --install --extension jei
```

构建 NeoForge 版使用 JDK 21 和 Gradle（已验证 9.2.1）。在仓库根运行 `node scripts/neoforge.mjs --mc-home "$MC_HOME" --gradle /path/to/gradle --test`。首次运行由 ModDevGradle 准备 NeoForge 21.1.251。MC_HOME 在这一步提供共用源码所需的 Forge 1.20.1 成员映射，也能用 `--mappings members.tsv` 指定已有表。用户安装构建产物无需映射文件和 Gradle。`--test` 使用独立数据生成进程，出现 MCBENCH_NEO_OK 表示运行时断言通过。测试类不进发行 JAR。

## Forge 1.20.1 通用扩展

先用 `mcenv host --extension jei --extension create` 查看所选构建的 `extensionTargets`。其中 `targetMatches` 核对游戏、加载器版本与端，无法确认加载器版本时为 null，`mods` 分列版本要求、已发现的版本和判断结果。版本必须在构建时确定而尚未构建的字段为 null。存在未知项时，以实际启动结果为准。加上 `--install` 才会写入实例。

可选扩展的模组依赖、适用端和脚本入口保存在 [扩展清单](../host/extensions/catalog.json)。扩展构建用 mcenv mods 按实际声明 ID 选择唯一启用的归档，允许用户重命名 JAR。缺失时会列出要核对的 ID。

下列通用扩展分别构建、安装。表中版本为本次验证组合。按目标目录实际安装的依赖版本编译，标为 installed 的依赖在构建时写成具体版本。基础 Host 无需这些模组。更换相关模组版本后重新构建。

| `--extension` | 适用端 | 读取或控制的范围 |
| --- | --- | --- |
| `kubejs` · KubeJS 2001.6.5-build.26、Rhino 2001.2.3-build.10、Architectury 9.2.14 | 两端 | 按阶段检查候选脚本，查询事件、绑定和配方构造器 |
| `crt` · CraftTweaker 14.0.60 | 两端 | 解析候选 ZenScript，查询加载器、类、全局对象和括号表达式 |
| `jei` · JEI 15.20.0.130 | 客户端 | 查看器配方交叉检索，可包含隐藏条目 |
| `emi` · EMI 1.1.24+1.20.1+forge | 客户端 | 查看器的输入、产物与分类 |
| `create` · Create 6.0.8 | 两端 | 处理配方、副产物与可选 HUD 区域 |
| `ftbquests` · ftbquests 2001.4.22、ftblibrary 2001.2.13 | 客户端 | FTB Quests 任务页、任务详情、依赖与进度 |
| `ldlib` · ldlib 1.0.33.b | 客户端 | LDLib 容器的真实槽位、储罐、进度和交互控件 |
| `gtceu` · gtceu 1.4.4、ldlib 1.0.33.b | 两端 | 服务端读取 GTCEu 的物品及流体配方，客户端可选读取探矿仪地图 |

例如，目标实例有 FTB Quests 和 LDLib 时，在新开发副本中按需安装界面读取器。

```sh
node scripts/host.mjs --virtual --pack "$MC_PACK" --extension ftbquests --extension ldlib
mcenv host -C "$LAB" --install --extension ftbquests --extension ldlib
```

使用 `--bench --virtual` 启动该客户端后，进入本地世界并用 `mcquery session` 查看 `screenReaders` 和 `recipeReaders`。Java 扩展在客户端初始化时调用 `ScreenReaders.register(1,id,reader)`。项目脚本使用 `plugin.screen(id,options,reader)`。二者共享控件引用、坐标校验、筛选和分页。

常规 Host 构建会生成 `build/mcbench.jar` 和 `build/mcbench-plugins.jar`。后者与 `build/deps` 下固定版本的 Gson 和 ASM 组件留在工具目录，仅在显式启用 `--startup-plugins` 时加载。普通项目插件由同一份 Node.js 可执行文件运行。不要把它们复制到 mods。缺库时可用 `node scripts/deps.mjs --fetch` 补齐。

构建 Host 需要本地 Forge 1.20.1 共享库、JDK 17 或 21 和上述脚本库。按需选择扩展，以目标实例 mods 里的 JEI 15、EMI 1.1 或 Create 编译。生成物在 build 下。只安装目标客户端实际需要的扩展。安装前按 JAR 内声明的模组 ID 和依赖范围检查，跳过 .disabled 文件。缺少依赖和明确的版本冲突会在写入前中止。无法比较的版本会保留 notices，实际兼容性由目标加载器验证。查询、安装、--bench 启动预检均按启用的模组 ID 定位 Host 和扩展。相同内容改名后仍可使用。同 ID 有多份或内容不同时，安装会报告冲突并保留原文件。主机也可以放在已安装 Forge 1.20.1 的独立专服测试目录。JEI 和 EMI 扩展限客户端。不要把开发工具加入发布包。

Create 扩展按目标实例的版本编译并写入对应的精确依赖。更换版本时请针对目标实例重建。配方读取器独立编译，可选的客户端 HUD 和交互区域若编译失败会显示编译器诊断，生成的 JAR 只含读取器。已实测 0.5.1.j 的配方读取和 6.0.8 的完整扩展构建。

启动时使用 mcenv 的 `--bench` 选项，或自行指定 JVM 选项 `-Dmcbench.dir=/tmp/唯一的新目录`。目录必须是绝对路径且尚不存在，使用简短路径以适应 Unix 套接字长度限制。Host 默认关闭。Unix 目录权限 0700，控制权限属于同一系统账号，避免在不受信任的共享账号环境启用。套接字不开放 TCP。客户端仅操作本地且未对外开放的单人世界，独立服务器通过自己的 Host 查询。

`mcenv session -C "$LAB"` 可以定位已托管进程的会话。将返回的 session 路径传给每个客户端的 `--session` 或设置 MCBENCH_DIR。启动就绪与世界就绪分开，`mcquery session` 查看当前操作。进程退出后不要继续使用该会话。查询对象引用由 Host 持有，在客户端换世界、玩家重建、区块卸载、方块实体被替换或引用被淘汰后需要重新取。界面令牌和槽位修订也只在当前界面有效。

协议基于 UTF-8 JSON Lines。首帧为 `{"id":1,"op":"session.open","args":{"version":1}}`，后续 id 顺序递增。请求上限 4 MiB，回复上限 24 MiB。单连接按顺序处理，最多 16 个连接，空闲超时 30 分钟。阻塞等待事件请另开连接。若错误标为 sent 或 delivery unknown，先查询实际状态再决定下一步。SDK 在发送下一条请求之前可重连同一进程。断开时结果未知的操作和已经排队的后续动作不会重放。只有带明确 stream 和 after 的事件读取可以在断线后向同一 Host 续读一次。

## 脚本扩展

```sh
node scripts/host.mjs --extension kubejs --extension crt
mcenv host -C "$LAB" --install --extension kubejs --extension crt
```

按目标实例选择扩展。kubejs 对应 KubeJS Forge 2001.6.5 和 Rhino 2001.2，crt 对应 CraftTweaker Forge 14。构建使用 MC_PACK/mods 内的实际 JAR。两项扩展支持独立服务端及集成服。客户端侧查询需要客户端。

在扩展清单里声明构建依赖和适用端。脚本扩展可以在 script 中声明脚本后缀、默认阶段与可用主题，构建时会把说明写入对应 JAR。注册时 Scripts.register 读取随附说明，扩展也可以显式提供 JsonObject。需要客户端的阶段由 clientStages 声明，localStages 可同时在专服使用，compileOnClient 决定编译能否在主菜单进行。查看器注册时声明是否支持 includeHidden。核心 Host 独立读取服务端配方、标签和锻造槽位。扩展可通过 GameQueries.registerRecipeReader 为当前配方补充信息，不适用时返回 null。

- outputs 和 fluids 分别表示可以公开的物品产物与流体产物。产物读取不全时返回 partial 为 true。
- fluidInputs 列出流体原料。每个候选包含从零计数的 slot、完整的 id 和 amount，同一个槽可有多个候选，读取不全时标记 fluidInputsPartial。
- 需要保留栈数据时，读取器可以接收第二个参数 RecipeStacks。用 read 读取物品栈，用 tag 为流体行补充 NBT，自动沿用本次的详情预算。未提供的类别省略相应字段，确认没有候选才返回空数组。额外属性归入 extensions 下相应名称。

## 集成测试

使用可信的 Forge 1.20.1 安装，设置 MC_HOME、MC_PACK、JAVA_HOME。先运行 README 的 deps 命令。以下命令适用于同时安装相关模组的实例，可以按上文选择部分扩展并删去对应测试开关。

```sh
node scripts/host.mjs --virtual --extension kubejs --extension crt --extension create --extension jei --extension emi
node scripts/test-host.mjs
node scripts/test-input.mjs
node scripts/test-engines.mjs
python3 -EBs scripts/test-forge.py --virtual --scripts --create --viewers
```

- test-host 使用原版注册表、配方管理器、临时数据包与私有套接字，验证客户端和 SDK。无套接字环境可以加 --data-only。
- test-input 在测试 JVM 内以合成窗口句柄调用真实 LWJGL 绑定。test-engines 使用实际 Rhino 和 ZenScript 解析器，两种脚本扩展都需要提前构建。
- test-forge 只运行受信任的版本及所选模组代码。默认启动 Forge 数据生成入口，在新临时目录检查 Host 和 ServerLevel 注入。--scripts 复制 KubeJS、Rhino、Architectury 和 CraftTweaker，先使用空的服务端脚本集验证查询和候选检查，再运行仓库自带的 [动态配方测试](../host/test/ScriptReload.java)。它在临时实例里生成一份脚本，重载三次，按原料和产物反查，再按 ID 核对竖排、横排和移除。不会复制目标实例的脚本和存档。--viewers 验证 JEI、EMI 读取器的注册。--virtual 附加虚拟输入组件。
- --create 将加载阶段限定在 Forge 初始化模组、建立注册表之后，避免触发开发映射专用的 Registrate 数据生成器。使用 Create 6.0.8 的砂砾粉碎和巧克力压块配方，核对副产物、概率、加工时间及流体原料用量。

这些检查不复制用户脚本、账号、存档或配置，也不启动游戏世界。界面操作、实际机器产出、完整重载和查看器索引需要在真实测试实例中另行确认。

### 限时脚本会话

构建好 kubejs、crt 和 create 扩展后运行下列命令。测试会话使用本机 Unix 套接字，保留 1 到 3600 秒，Ctrl-C 可以提前结束。处理请求的是 Forge 数据加载线程。命令只在测试期间开放。

```sh
python3 -EBs scripts/test-forge.py --scripts --create --serve 300
```

另开终端并设置相同的 MC_PACK、PATH 等变量，将 MCBENCH_DIR 设成上一步打印的目录。

```sh
export MCBENCH_DIR="/tmp/.../session"
mcquery session
mcquery server mods --id kubejs
mcquery kubejs members --of ServerEvents.recipes --id remvoe
mcquery kubejs members --of ServerEvents.recipes/custom --id id
mcquery crt members --of crafttweaker.api.item.IItemStack --id amount
node examples/replace-recipe.ts 0.25
mcquery server recipe --id create:crushing/gravel --details
mcquery server recipe --input fluid:create:chocolate --output create:bar_of_chocolate
```

mode 为 test-forge-data。remvoe 用来演示未命中时的拼写建议。--scripts 只包含所选引擎、它们的必要依赖和 Host 脚本扩展。--create 只加载砂砾粉碎和巧克力压块两条示例配方，启动会话前恢复 10% 的燧石基准。候选检查可以读到 25% 的新值，最后一次查询仍然是 10%。测试没有读取整合包中其他附属模组或运行用户脚本，不能据此判定完整整合包的最终状态。会话结束时删除临时实例和连接目录。
