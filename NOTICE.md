# 组件和来源

mc-tools 为独立开发工具。Host 元数据保留项目原有的 All Rights Reserved 声明。源码和发行包公开提供，保留原有授权声明。下列第三方项目各自保留其许可与权利。

| 组件 | 用途 | 来源 |
| --- | --- | --- |
| Node.js、Python、ripgrep、JDK | 命令、脚本、检索和 Java 工具 | 由用户环境提供 |
| Minecraft、Forge、NeoForge 和模组 | 实例、编译接口和实测数据 | 本地安装、官方仓库和构建时下载的依赖 |
| Gradle、ModDevGradle、NeoForm | 从源码构建 NeoForge 版 | 由 Gradle 开发环境提供 |
| ASM 9.7.1，含 commons、tree、analysis、util | 类分析、输入转接、可选启动变换 | [Maven Central](https://repo.maven.apache.org/maven2/org/ow2/asm/) |
| Gson 2.10.1 | Java 工具和启动变换的数据交换 | [Maven Central](https://repo.maven.apache.org/maven2/com/google/code/gson/gson/2.10.1/) |
| SrgUtils 0.5.6 | 读取本机映射 | [Forge Maven](https://maven.minecraftforge.net/net/minecraftforge/srgutils/0.5.6/) |
| Vineflower 1.10.1 | 按需反编译指定实现 | [Maven Central](https://repo.maven.apache.org/maven2/org/vineflower/vineflower/1.10.1/) |

上述运行环境、模组、游戏文件、映射与第三方 JAR 均未打进此 ZIP。Java 可选库的 Maven 坐标和固定 SHA-256 在 [runtime.mjs](src/java/runtime.mjs) 和发行清单中。mcget 的项目、版本和下载信息来自各服务，使用时遵循对应服务及项目的授权。
