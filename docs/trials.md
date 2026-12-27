# 跨整合包试用

## 四套 Forge 整合包的隔离加载

**判断兼容性时，先让目标加载器跑起来，保留本轮报错，再查目标数据。** 静态盘点能发现明显的缺失、重复和端别问题。版本后缀无法比较时，工具保留原始声明并提示。启动未报错也只说明走过的加载阶段，具体魔改要回读配方或观察实际行为。

本轮从下表的 Modrinth 版本取样，校验归档和清单 JAR 的 SHA-512。在临时副本用 JDK 17、Minecraft 1.20.1 共享库和 Forge 服务端加载入口初始化模组。用模组资源、标签和真实 RecipeManager 做重载和查询。配方数是该次成功进入管理器的不同 ID 数量，JAR 数不含测试 Host。未创建世界或进入客户端，未覆盖完整的服务器生命周期、原包全部脚本和机器实际产出。

| 样本 | Forge 清单 → 实测 | 运行条件 | 已加载配方 |
| --- | --- | --- | ---: |
| [The Vanilla Experience 1.20.1-6.16](https://modrinth.com/modpack/EnFnYkUj/version/X9XlrEqD) | 47.0.34 → 47.4.20 | 125 个服务端 JAR，抽查的 79 个归档配方 ID 全部可查 | 1,253 |
| [CaveStone 1.1.0](https://modrinth.com/modpack/3HsvIkiC/version/sH76UFa2) | 47.4.10 → 47.4.10 | 52 个 JAR 首次失败，另取 51 个加载，显式加入 OpenLoader 目录中的数据包，核对 17 个 ID | 3,831 |
| [Create Skyblock 0.12.1](https://modrinth.com/modpack/B88w7sdl/version/3TgWKmqR) | 47.3.22 → 47.4.20 | 49 个服务端 JAR，检查标签和配方，单独解析 ZenScript | 7,344 |
| [Create Live 5 1.3.2.1](https://modrinth.com/modpack/VUmd23oG/version/QKVowWlC) | 47.2.17 → 47.4.20 | 66 个 JAR 首次失败，65 个加载，另用 60 个且不带脚本引擎的副本复查类型缺失 | 8,552 |

表中只有 CaveStone 使用清单指定的 Forge 小版本。部分资源有反序列化错误，例如 Create Skyblock 加载时引用了缺失的 `create_dd:rubber_slab`。数量不能推断原版整合包正常开服或全部定义都生效。

### 实际报错与保留范围

- The Vanilla Experience 的独立客户端副本通过 `mcget add --offline` 写入 125 个 JAR，盘点无异常。服务端故障对照组仅移除 Collective，Forge 的退出码为 1。用 `mcenv diagnose --run-id "$RUN"` 和 `--full --source stdout` 都能取得 122 条不同的依赖请求及所需范围。崩溃报告保留 1,202 行。
- CaveStone 的清单把 RapidLeafDecay 2.0.2 标为服务端需要。实际构造模组时加载了客户端类 `MultiPlayerGameMode`，Forge 报 `invalid dist DEDICATED_SERVER`。`mcenv diagnose --local` 在 latest、debug 和崩溃报告里都能定位。后续配方测试只在临时副本移除了这个 JAR。另有 Sol Apple Pie 的无所属模组依赖段，工具保留两条原文供复核。
- Create Live 5 的 Not Enough Crashes 在此无界面入口初始化失败，涉及 `NecPlatform.instance`。仅在测试副本排除该 JAR 后继续。这个结果局限于所用入口。

### 配方查询与重载

对照组在原资源之上临时覆盖同一 ID，再撤掉覆盖。每轮重载后核对管理器内容。两个样本的四次切换都拒绝了旧游标，返回 `stale_query`。重查时每组的配方总数都保持不变。

| 操作 | 观察 |
| --- | --- |
| 用龙蛋和末地传送门框反查 | `endportalrecipe:craftable_end_portal` 是 3×3 配方。按原料和产物查、按 ID 查都读到 12 → 6 → 12。全表另有 13 条原料不透明。每页 7 条查 `furnacerecycle:` 的熔炼配方，三轮均为 4 页、26 个唯一 ID |
| 用橡木原木和木棍反查 | `cavestone:easier_sticks` 的产物一直为 16 根木棍，宽高依次为 1×2、2×1、1×2。`cavestone:easier_chests` 的 3×3 中心格标为 empty |
| 用压缩圆石和可疑沙砾反查 | `cavestone:create/crushing/compressed_to_gravel` 显示 2,250 tick、7 个沙砾、30% 的 3 个燧石、15% 的 2 个可疑沙砾。可疑沙砾带有 `BlockEntityTag.LootTable`，其值是 `cavestone:suspicious_gravel`。本次全表筛选另有 138 条未判定 |
| 在 Create Skyblock 查砂砾粉碎出燧石 | 无扩展时只有主产物，零命中且 `primary_only=1`。加载按 Create 0.5.1.j 构建的配方读取器后，4 批查完，命中 1 条，概率 10%，该筛选下 `skipped=0` |

Create Live 5 的砂砾筛选曾出现 27 条 `NullPointerException`。复查副本另去掉 KubeJS、Rhino、AdvJS、LootJS、KubeJS Create 及所有 overrides，只加载 60 个模组 JAR。其 8,552 个配方里有 27 条类型未注册。按序列化器分别查到 18 条挤压和 9 条刷怪配方，与这 27 个 ID 的集合完全相同。现在按产物能查到 `create_dd:ochrum_cobble`，仍保留 `partial` 和 `typeError`。查到刷怪配方的 ID 并不能说明已读到实体产物或流体用量。

以下命令分别用于已连接对应实例的 Host。先查运行时，遇到未判定再取对应 ID 和实现类。最后一行用于追查原始文件。

```sh
mcquery server recipe --type create:crushing --input minecraft:gravel --output minecraft:flint --details
mcquery server recipe --type create:crushing --input minecraft:gravel --output minecraft:flint --unresolved type_unavailable --limit 128
mcquery server recipe --serializer create_mechanical_extruder:extruding --limit 128
mcquery server recipe --serializer create_mechanical_spawner:spawner --limit 128
mcquery server recipe --output create_dd:ochrum_cobble --details
mcrg --id create_dd:acompat/create_mechanical_extruder/extruding/ochrum_cobble -t recipe
```

### 脚本与资源检查

- Create Skyblock 使用 CraftTweaker 14.0.58。3 份脚本中 2 份通过，1 份保留 11 条需要运行上下文的尖括号警告。在文本末尾注入语法错误，仍能定位到第 106 行第 14 列。
- Create Live 5 的 65 个 JAR 副本实际载入 3 份启动脚本。原包 37 份服务端脚本只交给 `mcdev check` 编译和检查引用，未执行。带目标 KubeJS Create 的 Host 将通用测试环境里的 146 条构造器参数数量警告降到 0。32 份通过，5 份因内联配方或引用查询上限为 partial。给 `crushing.js` 追加的语法错误定位到第 62 行第 16 列。
- CaveStone 的 `config/openloader/data/cavestone/data/cavestone/recipes/easier_sticks.json` 通过目标 Host 的配方反序列化。改为 1.20.1 不支持的单数目录 `data/cavestone/recipe/` 后，检查报 `recipe_layout`。
- 动态脚本另用仓库内的 [测试脚本](../host/test/ScriptReload.java) 进行。运行 `python3 -EBs scripts/test-forge.py --scripts`，KubeJS 实际注册、改形、删除配方。按原料和产物反查，依次命中 1×2、2×1 和零条，再用 ID 复核。构建条件见 [Host 集成测试](host.md#集成测试)。

## 另五套样本的只读检查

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
| 锻造槽位 | 下界合金锭作为添加物命中 9 份升级和 16 份纹饰配方。哨兵纹饰的铁胸甲只保留在 preview。对钻石胸甲基底返回有条件的钻石胸甲，与测试容器的实际组装一致。自定义子类没有独立产物证据时仍列为未判定 |
| Forge 隔离加载 | 流体筛选查到 250 mB 液态巧克力压成 1 根巧克力棒。砂砾粉碎中燧石 10% 改到 25% 的候选通过检查，回读仍为 10%。本地改成 90% 时示例拒绝生成候选 |

```sh
mcquery server recipe --input minecraft:oak_planks --limit 128
mcquery server recipe --input minecraft:oak_planks --unresolved opaque_ingredients
mcquery server recipe --input minecraft:netherite_ingot --type minecraft:smithing --limit 128
```

## 运行时范围

另用临时的原版 1.20.1 注册表和配方管理器检查资源选择、重载、标签失配和 CLI / SDK 连接。Forge 47.4.20 在隔离的数据生成环境中加载所选扩展，检查 MixinMerged 标记、KubeJS 编译、CraftTweaker 解析、查看器注册和 Create 的副产物。具体复现命令见 [Host 集成测试](host.md#集成测试)。没有启动上述五个完整游戏实例，没有真人或图形界面的试用结论。
