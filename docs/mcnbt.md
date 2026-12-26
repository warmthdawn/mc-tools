# mcnbt

```sh
mcnbt 'mods/create-1.20.1-6.0.8.jar!/assets/create/ponder/basin.nbt' --path /size --json
mcnbt 'saves/Lab/level.dat' --path /Data/LevelName
mcnbt 'saves/Lab/region/r.-1.0.mca' --chunk -1 4 --path /sections/0 --pretty
printf '%s' '{Count:3b}' | mcnbt - --from snbt --to nbt --compression gzip --out sample.nbt
```

默认读取 Java 版命名根标签的 NBT 或标准 SNBT，输出 SNBT。支持 gzip、zlib 和未压缩输入。区块用世界区块坐标，校验文件名和扇区范围。区域文件不支持外置 .mcc 区块和 LZ4。根路径省略，`--path` 按 JSON Pointer 读取，键中的 ~ 和 / 分别用 ~0 和 ~1 表示，列表下标从零开始。`--pack` 或 MC_PACK 只决定输入基准。不会自动扫描存档。

`--json` 保留 SNBT 字符串与输入类型信息。长整数带 L。转文本时，根名、空列表元素类型或非有限浮点等无法表达的信息会在 warnings 中提示。转二进制时默认保留原来的压缩方式，必须给 `--out` 新文件，拒绝覆盖。输出单独的子树时根名为空。普通文件与解压上限 64 MiB，单次最多读取两百万个标签。退出码 1 为字段不存在或区块未保存，2 为数据损坏、格式不支持或参数错误。

## 只读比较

```sh
mcnbt before.dat --diff after.dat --path /Data --limit 20 --json
```

--diff 输出 JSON。两侧按相同的指针和区块坐标读取，比较标签树，忽略压缩方式、根名和复合标签的键顺序。列表和数组按位置比较。数值保留类型与 64 位整数精度。添加或删除整个容器时只返回类型和大小，可再用 --path 查看其中字段。默认最多 50 项，truncated 表示还有其他差异。changed 表示是否发生变化，比较完成均退出 0。

比较两次 mcplay.stack({nbt:true}) 返回的非空物品标签时，可直接使用脚本接口。

```js
import {mcnbt} from 'mc-tools'
const tag = stack => mcnbt.parse(stack.snbt ?? '{}').root
const changes = mcnbt.diff(tag(before), tag(after), {limit:20})
```

这里把没有附加标签的情况按空复合标签处理。物品 ID 和数量应另看 stack 的 id 和 count。

