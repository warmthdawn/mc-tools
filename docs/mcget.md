# mcget

```sh
mcget match "$MC_PACK/mods/example.jar" --source mr
mcget search --source mcmod KubeJS
mcget info mcmod:2450
mcget info mr:kubejs
mcget search --mc 1.20.1 --loader forge 'Just Enough Items'
mcget versions --mc 1.20.1 --loader forge kubejs
mcget plan -C "$TARGET" --from ./release.mrpack iris indium
mcget why "$PLAN" sodium
mcget show "$PLAN" --notices
mcget apply "$PLAN" -C "$TARGET"
```

本地清点与单文件声明见 [mcenv mods](mcenv.md)。平台匹配需要显式指定 --source mr 或 --source cf。verified 需要与平台发布的文件摘要一致。百科外链按原页标注。百科搜索范围是第一页，无版本过滤。可用 `info mr:ID@版本ID` 或 `info cf:ID@文件ID` 取版本记录与变更。CurseForge API 使用环境变量 `CURSEFORGE_API_KEY`。

`plan` 只写实例外的缓存，`apply` 重新核对目录、清单与缓存后仅新增文件。也可以直接 `mcget add -C "$TARGET" --mc 1.20.1 --loader forge kubejs`。服务器从入口自动识别或传 `--side server`。版本支持精确 ID 或发布标签，可按 `--channel beta` 放宽。资源包和光影用 `search --kind resourcepack|shader`。

`--from` 接受固定版本的 Modrinth 或 CurseForge 整合包链接、导出包和清单。在清单后指定项目才做子集，省略项目会规划所有支持文件。不会复制 overrides。CurseForge 子集按平台依赖和清单文件 ID 选取。Modrinth 还会在缺少依赖边时有限探查包内其他候选的声明。安装和 mcenv 盘点按同一目标端选择有效依赖，禁用或仅对端生效的模组不能满足要求。缺少必需依赖、声明结构不完整或范围写法无法识别时，计划进入 review，add 停在写入前。用 show --notices 查明原因和原始约束。核实后可按计划 ID 显式 apply。已存在、主动禁用、同名冲突、来源不符的文件不会被替换。写入依赖目标文件系统支持硬链接。

版本带有无法比较的后缀或加载器版本未知时，保留 unverified_range 或 loader_version_unknown 提示，允许继续安装。ready 和 applied 只说明文件操作状态。是否兼容由目标环境加载结果确认。先在可信的独立副本中启动，再用 [mcenv diagnose](mcenv.md#获取本轮报错) 按 runId 查看本次异常。mcget 不执行下载的代码。

`--offline` 只读已有下载，`--fresh` 刷新元数据。每次调用输出一个 JSON。退出码 2 表示参数或本地约束，3 表示网络故障，4 表示 add 需要核对且没有写入。
