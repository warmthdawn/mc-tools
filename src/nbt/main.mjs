import { openSync,readSync,closeSync,fstatSync,writeFileSync } from 'node:fs'
import { gunzipSync,gzipSync,inflateSync,deflateSync } from 'node:zlib'
import { resolve,basename } from 'node:path'
import { isUtf8 } from 'node:buffer'
import { parse,integer,fail } from '../common/cli.mjs'
import { readMember } from '../common/member.mjs'
import { MAX,types,binary,encode,at } from './codec.mjs'
import { diff } from './diff.mjs'
import { parseText,stringify } from './text.mjs'

const help=[
  'mcnbt INPUT [--path /Data/LevelName] [--pretty] [--json]',
  'mcnbt before.nbt --diff after.nbt [--path /Data] [--limit 50] [--json]',
  'mcnbt r.-1.0.mca --chunk -1 4 --path /sections/0',
  'mcnbt - --from snbt --to nbt --compression gzip --out new.nbt',
  '  INPUT 可以是文件、JAR!/路径 或标准输入 -，相对路径取 --pack 或 MC_PACK',
  '  --from auto|nbt|snbt|mca   --to snbt|nbt    --compression keep|none|gzip|zlib',
  '  --out 仅创建新文件。--chunk 为世界区块坐标，--path 使用 JSON Pointer'
].join('\n')

function region(file,chunk,base){
  const [x,z]=chunk, name=basename(file).match(/^r\.(-?\d+)\.(-?\d+)\.mca$/i)
  if(!name)fail('region_name_required','需要 r.X.Z.mca 文件名用于核对区块')
  if(Math.floor(x/32)!==Number(name[1])||Math.floor(z/32)!==Number(name[2]))
    fail('wrong_region','所属区域为 r.'+Math.floor(x/32)+'.'+Math.floor(z/32)+'.mca')
  const data=file.includes('!/')?readMember(file,base,MAX):null
  const fd=data?null:openSync(resolve(base,file),'r')
  try{
    const size=data?data.length:fstatSync(fd).size
    function read(offset,n){
      if(offset<0||offset+n>size)fail('damaged_region','区块索引或扇区越界')
      if(data)return data.subarray(offset,offset+n)
      const b=Buffer.allocUnsafe(n)
      if(readSync(fd,b,0,n,offset)!==n)fail('damaged_region','区块读取中断')
      return b
    }
    const idx=((x&31)+(z&31)*32)*4, header=read(0,8192)
    const offset=header.readUIntBE(idx,3)*4096, count=header[idx+3]
    if(!offset&&!count)fail('chunk_not_saved','区块尚未保存 '+chunk.join(' '))
    if(offset<8192||!count||offset+count*4096>size)fail('damaged_region','区域表中的扇区无效')
    const tag=read(offset,5), len=tag.readUInt32BE(0), method=tag[4]
    if(!len||len+4>4096*count)fail('damaged_region','区块长度无效')
    if(method&128)fail('external_chunk','此区块存放在外部 .mcc 文件中')
    const compression=({1:'gzip',2:'zlib',3:'none'})[method]
    if(!compression)fail('unsupported_compression','区块压缩类型 '+method)
    return {data:read(offset+5,len-1),compression}
  } finally {if(fd!==null)closeSync(fd)}
}
function stdin(){
  const rows=[]
  let length=0
  for(;;){
    const bytes=Buffer.allocUnsafe(65536),n=readSync(0,bytes)
    if(!n)break
    length+=n
    if(length>MAX)fail('size_limit','标准输入超过 64 MiB')
    rows.push(bytes.subarray(0,n))
  }
  return Buffer.concat(rows,length)
}
function detect(data){
  if(data[0]===31&&data[1]===139)return 'gzip'
  if((data[0]&15)===8 && data[0]>=16 && ((data[0]<<8)+data[1])%31===0)return 'zlib'
  return 'none'
}
function inflate(data,mode){
  const fn=mode==='gzip'?gunzipSync:mode==='zlib'?inflateSync:null
  return fn?fn(data,{maxOutputLength:MAX}):data
}

function load(path,o){
  const base=resolve(o.pack||process.env.MC_PACK||'.')
  let from=o.from??'auto', to=o.to??'snbt', chunk=o.chunk??null
  if(!['auto','nbt','snbt','mca'].includes(from)||!['nbt','snbt'].includes(to))fail('usage','无效的 --from 或 --to')
  if(to==='nbt'&&(!o.out||o.json||o.pretty))fail('usage','二进制输出需 --out 新文件，不能与 --json 或 --pretty 同用')
  if(o.compression && (to!=='nbt'||!['keep','gzip','zlib','none'].includes(o.compression)))fail('usage','无效的 --compression')
  if(o.out==='-'||o.out&&o.json)fail('usage','--out 仅用于另存新文件')
  if(from==='auto'&&path.toLowerCase().endsWith('.mca'))from='mca'
  if(chunk){
    if(!Array.isArray(chunk)||chunk.length!==2)fail('usage','需要 --chunk X Z')
    chunk=chunk.map(n=>integer(n,'--chunk',-2147483648,2147483647))
  }
  if((from==='mca')!==!!chunk)fail('usage','仅 MCA 输入需要 --chunk X Z')
  let data,compression
  if(from==='mca')({data,compression}=region(path,chunk,base))
  else {
    data=o.input!==undefined?Buffer.from(o.input):path==='-'?stdin():readMember(path,base,MAX)
    if(data.length>MAX)fail('size_limit','输入超过 64 MiB')
    compression=from==='snbt'?'none':detect(data)
  }
  data=inflate(data,compression)
  if(from==='auto'){
    const maybeText=isUtf8(data)&&!data.includes(0)&&(data[0]>12 || /^\s*[\[{"']/.test(data.toString('utf8',0,64)))
    from=maybeText?'snbt':'nbt'
  }
  if(from==='snbt'&&!isUtf8(data))fail('invalid_snbt','需要 UTF-8 文本')
  const {root,name}=from==='snbt'?parseText(data.toString()):binary(data)
  return {root,name,chunk,compression,from}
}

export function readNBT(path,o={}){
  const {root,name,chunk,compression,from}=load(path,o)
  const to=o.to??'snbt'
  const pointer=o.path??'',node=at(root,pointer)
  const result={path,chunk,pointer,type:types[node.type],name,compression,from}
  if(to==='nbt'){
    const output=o.compression&&o.compression!=='keep'?o.compression:compression
    const raw=encode(node,pointer?'':name)
    const bytes=output==='gzip'?gzipSync(raw):output==='zlib'?deflateSync(raw):raw
    writeFileSync(o.out,bytes,{flag:'wx'})
    return {...result,out:o.out,bytes:bytes.length,outputCompression:output}
  }
  const {snbt,warnings}=stringify(node,o.pretty)
  if(!pointer && name)warnings.push('named_root')
  if(o.out)writeFileSync(o.out,snbt+'\n',{flag:'wx'})
  return {...result,snbt,warnings}
}

export function main(args){
  const copy=[...args], i=copy.indexOf('--chunk')
  let chunk
  if(i>=0)chunk=copy.splice(i,3).slice(1)
  const {values:o,positionals}=parse(copy,['pack','from','to','path','out','compression','diff','limit'],['pretty'])
  if(o.help){console.log(help);return}
  if(positionals.length!==1)fail('usage','需要输入文件名或 -，参见 mcnbt --help')
  try{
    if(o.diff){
      if(o.to||o.out||o.compression||o.pretty)fail('usage','--diff 不能和转换选项合用')
      if(positionals[0]==='-'&&o.diff==='-')fail('usage','标准输入只能读取一次')
      const before=load(positionals[0],{...o,chunk}),after=load(o.diff,{...o,chunk})
      const result=diff(before.root,after.root,o)
      console.log(JSON.stringify({ok:true,before:positionals[0],after:o.diff,...result}))
      return
    }
    if(o.limit)fail('usage','--limit 需要 --diff')
    const result=readNBT(positionals[0],{...o,chunk})
    if(o.json)console.log(JSON.stringify({ok:true,...result}))
    else {
      if(!o.out)console.log(result.snbt)
      for(const warning of result.warnings??[])console.error('mcnbt: SNBT 无法保留 '+warning)
    }
  }catch(error){
    if(!['chunk_not_saved','missing_field'].includes(error.code))throw error
    if(o.json)console.log(JSON.stringify({ok:false,error:{code:error.code,message:error.message}}))
    else console.error(error.message)
    return 1
  }
}
