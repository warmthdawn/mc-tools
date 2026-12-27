# mcdecomp

从 `mcjava --game` 结果复制 `path`。NeoForge 1.21.1 的命名类通常直接反编译即可。若输入为原版混淆类，可指定 `--mapped --namespace obf` 并让 `--pack` 指向 1.21.1 的 NeoForge 实例，使用本地官方映射。建议使用 JDK 21。

```sh
mcdecomp 'mods/example.jar!/demo/Example.class'
mcdecomp 'mods/example.jar!/demo/Example.class' --method 'demo.Example#tick(I)V' --mapped
mcdecomp mods/example.jar --class demo.Example --method 'tick(I)V' --bytecode
mcdecomp mods/example.jar --class demo.Example --sources /path/to/example-sources.jar
mcdecomp mods/example.jar --package demo.api --limit 8 --json
```

[准备 Java 依赖](mcjava.md)。选择完整类路径，或者明确指定一个包。不隐式反编译整包。外部类和内部类一起在临时目录处理，输入文件始终只读。Vineflower 版本固定为 1.10.1，也可显式指定可信的 `VINEFLOWER_JAR`。默认保留目标符号。需要 Forge 1.20.1 的可读名称时加 `--mapped`。

mcjava 的 path 和 caller 可原样用作第一个参数和 --method。按名称会返回可见的同名重载，按完整描述符可进一步限定。临时字节码副本里的方法标记用来定位反编译文本。编译器生成的桥接、隐式构造等方法可能被反编译器省略，遇到这种情况请用 --bytecode。指定源码归档时只按外部类路径查找，支持按名称筛方法，来源版本由调用方确认。

`--json` 附带 kind、methods 和 files。package 限定直接子类文件，超过上限会报错。只对信任的文件运行 JDK 和反编译器。
