# mcnbt

读取 Java 版 NBT、SNBT 和区域文件，默认输出 SNBT。输入可以是文件、归档内的 `JAR!/路径` 或标准输入 `-`。相对路径以 `--pack`、`MC_PACK` 或当前目录为根。

## 读字段

```sh
printf '%s' '{item:{count:3b}}' | mcnbt - --from snbt --path /item/count
mcnbt 'saves/MyWorld/level.dat' --path /Data/LevelName
mcnbt 'saves/MyWorld/region/r.-1.0.mca' --chunk -1 4 --path /sections/0 --pretty
```

替换示例里的存档目录名。`--path` 使用 JSON Pointer，列表下标从 0 开始。键名中的 `~` 和 `/` 分别转成 `~0` 和 `~1`。省略路径读取根标签。`--chunk` 填世界区块坐标，工具会核对区域文件名。暂不支持外置 `.mcc` 区块和 LZ4。

## 比较两份数据

```sh
mcnbt before.dat --diff after.dat --path /Data --limit 20
```

`--diff` 返回 JSON。比较完成都退出 0，是否有差异看 `changed`，还有未列出的变化时 `truncated` 为 true。两侧使用相同路径和区块坐标。复合标签忽略键顺序，列表和数组按位置比较。数值保留类型及 64 位整数精度。新增或删除整个容器只列出类型和大小，可用 `--path` 深入读取。

## 转换为二进制

```sh
printf '%s' '{Count:3b}' | mcnbt - --from snbt --to nbt --compression gzip --out sample.nbt
```

`--out` 必须是新文件。压缩可选 `keep`、`gzip`、`zlib` 或 `none`。转成文本时用 `--json` 查看 `warnings`，检查根名、空列表元素类型和非有限浮点的转换损失。

文件与解压上限 64 MiB，单次最多读取两百万个标签。退出码 1 表示字段不存在或区块未保存，2 表示格式、数据或参数错误。
