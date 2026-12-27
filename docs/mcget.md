# mcget

查远端项目、匹配发布文件、下载模组。盘点已经安装的 JAR 或排查缺失依赖用 [mcenv mods](mcenv.md#查本地模组)。

## 查项目和版本

```sh
mcget search --mc 1.20.1 --loader forge 'Just Enough Items'
mcget versions --mc 1.20.1 --loader forge mr:jei
mcget info mr:jei
mcget search --source mcmod KubeJS
```

- `mr:` 指 Modrinth，`cf:` 指 CurseForge，后者需要设置 `CURSEFORGE_API_KEY`。查具体版本或变更用 `mcget info mr:项目ID@版本ID` 或 `mcget info cf:项目ID@文件ID`。
- 百科搜索只查第一页，不按版本过滤。用返回的编号运行 `mcget info mcmod:编号` 查看原页列出的外链。
- 有本地文件时用 `mcget match "$JAR" --source mr` 或 `--source cf` 反查发布记录。看 `verified` 确认摘要是否一致。
- 资源包和光影搜索分别传 `--kind resourcepack`、`--kind shader`。`--fresh` 刷新元数据，`--offline` 仅用已有缓存。

## 预览并安装

将 `MC_PACK` 指向目标实例。自动识别不到版本时传 `--mc`、`--loader` 和 `--loader-version`，服务端可加 `--side server`。

```sh
mcget plan -C "$MC_PACK" mr:jei
```

`plan` 只写实例外的缓存。复制返回的 `plan` 值作为 `PLAN`，检查新增文件和依赖。`why` 的最后一个参数填计划中要追查的项目。

```sh
mcget show "$PLAN"
mcget show "$PLAN" --notices
mcget why "$PLAN" jei
```

| `status` | 下一步 |
| --- | --- |
| `ready` | 确认目标和文件后运行 `mcget apply "$PLAN" -C "$MC_PACK"` |
| `review` | 核对缺失依赖、声明不完整或范围不明的条目。手动 `apply` 会按该计划写入 |
| `unchanged` | 无需新增文件 |

直接安装用 `mcget add -C "$MC_PACK" mr:jei`。遇到 `review` 会停止写入并返回 4。退出码 2 表示参数或本地约束，3 表示网络错误。

安装需要目标文件系统支持硬链接。工具只新增文件，保留已有、禁用或冲突的文件。留意 `unverified_range` 和 `loader_version_unknown` 提示。启动后如有报错，用 [mcenv diagnose](mcenv.md#获取本轮报错) 查本次运行。

## 从整合包清单取模组

```sh
mcget plan -C "$MC_PACK" --from ./release.mrpack
```

`--from` 接受指定版本的 Modrinth 或 CurseForge 整合包链接、导出包和清单。只取部分项目时在末尾加项目名。默认规划支持的必选文件，包含可选文件时加 `--optional`。覆盖目录 `overrides` 需另行处理。
