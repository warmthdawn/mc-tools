# 变更记录

## 0.2.0-rc.2

- [安装包](docs/release.md) 包含 11 个命令、JS / TS SDK、Agent Skill、示例和预构建 JAR。构建脚本和测试套件在源码仓库单独维护。
- [连接游戏](docs/host.md) 支持 Forge 1.20.1 和 NeoForge 1.21.1。Forge 可选扩展列出了所需模组、版本和运行端。
- 升级已有实例时，关闭游戏，在新工具目录执行 `mcenv host --upgrade`。需要还原时执行 `mcenv host --rollback`。
