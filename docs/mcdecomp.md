# mcdecomp

先[准备 JDK 和依赖](mcjava.md)。从 `mcjava callers --json` 的同一行复制 `path` 和 `caller`，分别传给第一个参数和 `--method`。归档路径可以含多层 `!/`，建议用引号包住。

```sh
mcdecomp "$CLASS_PATH" --method "$CALLER"
```

也可以从 JAR 指定类。下面在工具目录直接读取发行包中的 Host。

```sh
JAR="$PWD/build/mcbench.jar"
mcdecomp "$JAR" --class dev.mcbench.Workbench --method 'enabled()Z'
mcdecomp "$JAR" --class dev.mcbench.Workbench --method 'enabled()Z' --bytecode
```

| 需求 | 用法 |
| --- | --- |
| 看指定重载 | `--method 'tick(I)V'`。只给方法名会列出可见的同名重载 |
| 查看桥接方法、隐式构造或被省略的方法 | `--bytecode` 调用 javap |
| 读已有源码包 | `--sources "$SOURCES_JAR"` 按外部类路径查找，请先核对源码版本 |
| 批量读一个包的直接成员 | `--package demo.api --limit 8`，默认最多 20 个外部类，硬上限 64 |
| 在脚本里处理 | `--json` 返回 `kind`、`methods` 和 `files` |

默认用 Vineflower 1.10.1 反编译外部类及其内部类。可用 `VINEFLOWER_JAR` 指向其他可信版本。Forge 1.20.1 需要可读名称时加 `--mapped`。NeoForge 1.21.1 的命名类可直接读取，原版混淆类用 `--mapped --namespace obf`，并用 `--pack` 指定对应实例。
