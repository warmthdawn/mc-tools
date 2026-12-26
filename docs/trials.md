# 跨整合包试用

三位独立 Agent 分别从 Forge 配方追踪、Fabric 迁移和 NeoForge 兼容性检查入手。都从命令行帮助、SDK 和用户文档出发，只读访问样本。以下记录用于复现问题和判断哪些结论仍需进入游戏确认。

| 样本 | 游戏与加载器 | 本地归档数 | 复查结果 |
| --- | --- | ---: | --- |
| Star Technology | 1.20.1 Forge 47.4.20 | 229，含 5 个禁用 | 3 条误报缺失已消除，剩余 1 条范围不符、19 条无法判定，另有 1 个清单覆盖不全 |
| GregTech Leisure | 1.20.1 Forge 47.4.16 | 74 | 6 条无法判定，能追到原始配方和删除它的脚本 |
| Fabulously Optimized 6.5.0 | 1.21.1 Fabric 0.19.3 | 48 | 两份含未转义控制字符的清单已识别，保留文件与行列告警 |
| Additive 26.7.0 | 1.20.1 Fabric 0.20.1 | 59 | 3 条无法判定，另有两个仅服务端需要的清单项未纳入客户端 |
| Universalized Optimized 1.0 | 1.21.1 NeoForge 21.1.194 | 13 | 2 条范围不符和 2 条无法判定，保留原始约束 |

前两套使用本地实例。后三套来自 Modrinth 版本 N276l2ON、5IoaFRBG、uQPo6CNj，仅准备清单与客户端模组，120 个 JAR 的 SHA-512 均与清单相符。没有展开 overrides 或执行这些样本。归档数与加载模组数可能不同。范围不符表示所读声明与目标版本不一致，不能单独断言启动失败。

## 从试用反馈到修正

**追踪配方。** 两个 Forge 样本都有同一份 AE2 控制器配方。GregTech Leisure 的脚本按配方 ID 删除，Star Technology 的脚本按产物删除后另建配方。仅搜旧 ID 会漏掉后者。实测重复传 --field 曾只取最后一个，现已支持一次查看多种结构。

```sh
mcrg --output ae2:controller --ids --json mods kubejs
mcrg --id ae2:network/blocks/controller -t recipe --field result --field 'results/*'
mcrg -F -t script -e ae2:network/blocks/controller -e ae2:controller -C2
```

**排除误报。** Star Technology 的 Zume 同时提供两套加载器清单。按 Forge 选取后 Minecraft 的版本符合。KotlinForForge 来自没有外层模组 ID 的容器，Commonality 位于两层 JarJar 中。现在 --deps 的 found.via 保留内嵌路径。带 -forge 与 -SNAPSHOT 的版本恰等于包含端点时也能正确判断。原试用 Agent 复核了上述 5 条依赖。

**比较两个 Fabric 包。** 从 Fabulously Optimized 到 Additive，完整对比返回 223 个 ID 差异，限定 --top-level 为 73 个，用 --id sodium 只返回目标的一行。前者的 indium 是 Sodium 提供的别名。--deps indium 显示解析去向，避免把空结果误读为没有依赖。

**追踪内嵌注入。** NeoForge 样本里，C2ME 的 27 个内嵌 JAR 中有一个包含针对 Options 的 MixinGameOptions。默认扫描会报告跳过的数量。给 mcjava mixins 加 --nested 后可直接将 !/ 路径交给 mcdecomp。末页的 nextOffset 为 null。该命中只说明注解声明。

**控制返回量。** 在原版 1.20.1 的 client-extra JAR 所在目录，用相对文件名执行 mcrg --input minecraft:iron_ingot，共命中 34 份直接声明。完整 --json 输出 15,759 字节，--ids 文本为 721 字节，--group-by type 的两行汇总为 60 字节。按问题决定是否需要路径、逐项声明或汇总。字节数只用于比较输出量。

## 显式引用和用途分开核对

```sh
mcrg -t recipe --nested --json --stats --ref minecraft:iron_ingot --ref minecraft:netherite_ingot \
  --ref minecraft:stone --ref minecraft:diamond --ref minecraft:stick --ref minecraft:water mods
```

用 Python 的 zipfile 和 json 独立递归读取原版 client-extra JAR 及两个整合包的 mods 归档。逐个比对来源路径、JSON Pointer、键或字符串值、完整 ID 和重复次数。原版命令把 mods 换成 JAR 路径。

| 来源 | 配方文档 | 引用位置 | 用途待查 | 缺失或多出的位置 |
| --- | ---: | ---: | ---: | ---: |
| 原版 1.20.1 | 1,175 | 202 | 0 | 0 |
| Star Technology | 20,757 | 342 | 67 | 0 |
| GregTech Leisure | 2,270 | 83 | 24 | 0 |

原版的 `--input minecraft:netherite_ingot --recipe-type minecraft:smithing_transform` 从漏查改为命中 9 份声明。GregTech Leisure 的 `toolbelt:belt_via_sewing` 在 `/recipes/0/recipe/materials/2/ingredient/item` 写有铁锭，`--ref` 保留位置和 unknown。后三个优化包样本的 mods 归档均没有配方文档。以上对照限于六个 ID 的显式引用，未校验所有角色判断、脚本计算结果或实际机器行为。

## 运行时检索

以下检查在隔离环境中完成，未读取玩家存档。先用 `node scripts/test-host.mjs --data-only` 复现配方管理器和动态注册表的结果。完整命令行和 SDK 分页测试用 `node scripts/test-host.mjs`。

| 检查 | 观察 |
| --- | --- |
| 仅在内存中创建配方 | 同一 ID 从铁锭产物替换为钻石后立即读到新值，移除后没有命中，全程没有配方文件 |
| 原版 1.20.1 加一条临时配方 | 橡木木板反查在 1,175 份配方中命中 49 份。无法读取原料的配方从 38 降到 13，待查列表保留 ID 和实现类 |
| 锻造槽位 | 下界合金锭作为添加物命中 9 份升级和 16 份纹饰配方。纹饰使用注册表提供的预览装备，不能据此推断实际加工结果 |
| Forge 隔离加载 | 流体筛选查到 250 mB 液态巧克力压成 1 根巧克力棒。砂砾粉碎中燧石 10% 改到 25% 的候选通过检查，回读仍为 10%。本地改成 90% 时示例拒绝生成候选 |

```sh
mcquery server recipe --input minecraft:oak_planks --limit 128
mcquery server recipe --input minecraft:oak_planks --unresolved opaque_ingredients
mcquery server recipe --input minecraft:netherite_ingot --type minecraft:smithing --limit 128
```

## 运行时范围

另用临时的原版 1.20.1 注册表和配方管理器检查资源选择、重载、标签失配和 CLI / SDK 连接。Forge 47.4.20 在隔离的数据生成环境中加载所选扩展，检查 MixinMerged 标记、KubeJS 编译、CraftTweaker 解析、查看器注册和 Create 的副产物。具体复现命令见 [Host 集成测试](host.md#集成测试)。没有启动上述五个完整游戏实例，没有真人或图形界面的试用结论。
