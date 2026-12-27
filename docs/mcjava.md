# mcjava

```sh
node scripts/deps.mjs --mc-home "$MC_HOME"
mcjava class GTRecipe
mcjava members 'com.example.Machine#tick'
mcjava map 'ItemStack#getCount()I'
mcjava callers 'ItemStack#getCount()I' mods/example.jar --mapped --limit 5 --json
mcjava refs 'example.Machine#energy:I' mods
mcjava parents example.Machine mods --game
mcjava children example.IMachine
mcjava overrides 'example.IMachine#tick()V'
mcjava mixins net.minecraft.world.item.ItemStack
mcjava class net.minecraft.world.item.ItemStack mods --game --mixins --json
mcjava annotations example.Machine
```

使用 JDK 17 或更新版本。依赖准备命令从游戏库、Gradle 和 Maven 缓存寻找固定摘要的依赖，缺少时可显式加 `--fetch`。不会执行被查模组。查询默认读取 `MC_PACK/mods` 顶层 JAR，或指定 JAR 和目录列表。只有 --game 追加目标平台的游戏 JAR，单用 --game 就只查游戏。默认跳过内嵌 JAR 并返回 skippedNested 和 complete=false。--nested 最多进入三层，每个内嵌 JAR 最大 32 MiB，总计 512 MiB、2048 个。返回的 !/ 路径可以直接交给 mcdecomp。多版本 JAR 的 META-INF 下版本覆盖类仍未纳入。

使用 --game 或自动映射时，通过 mcenv inspect 读取目标证据，需要 Python 3.11+。可选择 Forge 1.20.1 或 NeoForge 1.21.1。其余明确不匹配的实例返回 game_target_mismatch。scope.target.verified 为 false 表示未读到完整的版本和加载器。其他版本可直接传目标 JAR 和对应的 --mappings 表，mcdecomp 使用自定义映射时也不会自动追加固定版本的游戏类。

NeoForge 使用官方命名空间。自动选择只查目标 21.1.x 版本的游戏库，依次检查安装目录的客户端、服务端和本工具的 ModDevGradle 产物。正式安装中，`--game` 从同版 universal 读取 NeoForm 版本，一并检索基础游戏类、该端的补丁类和 NeoForge 自身的类。同名游戏类只读补丁版本，返回实际来源路径。要搜索 universal 中的内嵌依赖，添加 `--nested`。缺少对应 JAR 返回 game_jar_missing，可以直接传入匹配的已有 JAR。使用 `map` 或 `--mapped` 时读取本地 NeoForm 或游戏库里的 1.21.1 客户端官方映射，结果只列 named 和 obf。没有映射也可以用 `mcjava members 'ItemStack#getCount()I' --game` 直接查命名类。

符号为完整类名或精确短名，支持 `Owner#method(I)V`、`Owner#method(I)` 或 `Owner#field:I`。短名可能命中多个包。class 给出声明与直接父类，parents、children 沿所选 JAR 继续查，缺失的父类标成 unresolved。overrides 给出子类型里同签名的实例方法候选，尚未模拟 JVM 的访问权限和动态分派。refs 读取类型、调用、句柄、字段等指令或声明，callers 只读调用和方法句柄。加 --inherited 可追踪符号所有者为子类的引用。静态扫描无法证明反射、脚本和运行时注入的结果。

`--mapped` 按 Forge 1.20.1 对应的 Mojang 和 MCP 文件建立本机映射表。输入可以是 named、SRG、obf 符号，`--namespace` 指目标字节码的命名空间。可以显式提供 `--mappings members.tsv`。映射不会写入游戏目录。原始 symbol、descriptor、caller、path 可交给 mcdecomp。line 为编译时 LineNumberTable，可能缺失。退出码 0 命中，1 无命中，2 参数、读取或依赖失败。

给 class 加 --mixins 时，mixedBy 列出所选 JAR 里以这个类为目标的 @Mixin 类名，mixinEvidence 为 declared。用 mixins 子命令再看注解与声明文件。--game 单独使用只扫描游戏 JAR，检查模组的声明要同时选中 mods。静态命中可能受加载条件影响。需要了解当前实际加载的实现时，可用 [mcquery](mcquery.md) 的 --mixins。
