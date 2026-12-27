# mcjava

查 JAR 中的类、成员、调用点和 Mixin 声明。使用完整 JDK，Forge 1.20.1 用 JDK 17，NeoForge 1.21.1 用 JDK 21。首次使用时在工具目录准备依赖。

```sh
node scripts/deps.mjs --fetch
```

## 从一个方法找到调用者

可直接用发行包中的 Host JAR 练习。要查自己的模组，把 `JAR` 换成目标文件的绝对路径。

```sh
JAR="$PWD/build/mcbench.jar"
mcjava class Workbench "$JAR"
mcjava members 'Workbench#enabled' "$JAR"
mcjava callers 'Workbench#enabled()Z' "$JAR" --limit 5 --json
```

从 `rows` 取 `path` 和 `caller`，交给 [mcdecomp](mcdecomp.md) 查看方法。若要查字段读写、类型引用或方法句柄，改用 `refs`。沿子类查找引用时加 `--inherited`。

| 目标 | 传给 mcjava 的操作和符号 |
| --- | --- |
| 类名、父类与接口 | `class example.Machine`、`parents example.Machine` |
| 实现类和重写候选 | `children example.IMachine`、`overrides 'example.IMachine#tick()V'` |
| 指定重载 | `members 'example.Machine#tick(I)V'`，省略返回类型可写 `tick(I)` |
| 字段引用 | `refs 'example.Machine#energy:I'` |
| 类或成员注解 | `annotations example.Machine` |

短类名按名称精确匹配，重名时用完整包名。查不到时先看 `scope`、`issues`、`complete` 和 `skippedNested`。有 `nextOffset` 时传给 `--offset` 续页。退出码 0 命中，1 未命中，2 表示参数、读取或依赖错误。

## 选择扫描范围

相对路径以 `--pack`、`MC_PACK` 或当前目录为根。可在符号后指定多个目录和 JAR。

| 参数 | 搜索范围 |
| --- | --- |
| 不传路径 | 默认扫描实例 `mods/` 顶层 JAR |
| `--game` | 只扫描目标版本的游戏类 |
| `mods --game` | 模组和游戏类一起查 |
| `--nested` | 追加内嵌 JAR，最多三层，单个 32 MiB，合计 512 MiB、2048 个 |

多版本 JAR 的 `META-INF/versions/` 覆盖类不在扫描范围内。父类缺失时会标 `unresolved`。静态调用点不能覆盖反射和动态分派。

## 目标版本与映射

```sh
mcjava map 'ItemStack#getCount()I'
mcjava callers 'ItemStack#getCount()I' mods --mapped --limit 5
mcjava class net.minecraft.world.item.ItemStack mods --game --mixins --json
```

`--game` 和自动映射通过 [mcenv inspect](mcenv.md) 识别实例，需要 Python 3.11+。若 `scope.target.verified` 为 false，先核对实例和 `MC_HOME`。其他游戏版本可显式传 JAR 和 `--mappings members.tsv`。

- Forge 1.20.1 通过本地 Mojang 和 MCP 文件转换 `named`、`srg`、`obf`。`--namespace` 指定目标字节码使用的命名空间。
- NeoForge 1.21.1 优先读当前端的命名类。同名类以补丁版本为准。缺官方映射时仍可用 `mcjava members 'ItemStack#getCount()I' --game`。遇到 `game_jar_missing` 可传匹配版本的 JAR。
- `class --mixins` 的 `mixedBy` 列出选中 JAR 中声明以该类为目标的 Mixin。用 `mcjava mixins net.minecraft.world.item.ItemStack mods` 查注解和来源，运行时合并标记见 [mcquery](mcquery.md#已加载实现的-mixin-来源)。
