import {lstatSync,readFileSync,readdirSync} from 'node:fs'
import {basename,join,relative,resolve} from 'node:path'
import {fail} from '../common/cli.mjs'

const MAX=524288
const pattern=/\.(?:mcfunction|js|zs|json|mcmeta|png)$/i
function logical(name){
  const normalized=name.replaceAll('\\','/').replace(/^(?:\.\/)+/,'')
  if(!normalized||normalized.length>1024||normalized.startsWith('/')||/^[a-z]:/i.test(normalized)||
    normalized.split('/').some(x=>!x||x==='.'||x==='..')||/[\u0000-\u001f]/.test(normalized))
    fail('invalid_path','需要相对于整合包或数据包的候选路径',{path:name})
  return normalized
}
function diskName(abs,base){
  const path=abs.replaceAll('\\','/')
  return path.match(/(?:^|\/)((?:kubejs|scripts|data|assets)\/.+)$/)?.[1]??(base?relative(base,abs):basename(abs))
}
export function candidates({files,paths,path,content,type,stage}={}){
  const records=[],seen=new Set()
  let total=0
  function add(raw,value){
    const name=logical(raw)
    if(seen.has(name))fail('duplicate_path','候选路径重复 '+name)
    if(typeof value!=='string'&&!(value instanceof Uint8Array))fail('candidate_required','候选内容需要字符串或字节数组')
    const size=Buffer.byteLength(value)
    if(size>(name.endsWith('.png')?8*1024*1024:MAX)||(total+=size)>16*1024*1024||records.length>=128)
      fail('candidate_too_large','一次最多 128 个候选和 16 MiB，文本每个 512 KiB，PNG 每个 8 MiB',{path:name})
    seen.add(name)
    let source=value
    if(typeof value!=='string'){
      if(name.endsWith('.png'))source=Buffer.from(value)
      else try{source=new TextDecoder('utf-8',{fatal:true}).decode(value)}
      catch{fail('invalid_utf8','文本需要 UTF-8',{path:name})}
    }
    const kind=type??(name.endsWith('.js')?'kubejs':name.endsWith('.zs')?'crt':
      name.endsWith('.mcfunction')?'mcfunction':name.endsWith('.png')?'png':
      name.endsWith('.mcmeta')||/(^|\/)assets\//.test(name)?'resource':/(^|\/)data\//.test(name)?'data':
      name.endsWith('.json')?'json':'unknown')
    if(!['kubejs','crt','mcfunction','png','resource','data','json','unknown'].includes(kind))
      fail('bad_type','未知类型 '+kind)
    const scriptStage=kind==='kubejs'?(stage??name.match(/(?:^|\/)(startup|client|server)_scripts\//)?.[1]??'server'):
      kind==='crt'?(stage??'crafttweaker'):undefined
    if(kind==='kubejs'&&!['startup','client','server'].includes(scriptStage))fail('bad_stage','脚本阶段无效')
    const address=name.match(/(?:^|\/)(assets|data)\/([^/]+)\/(.+)$/)
    const asset=address&&{side:address[1]==='data'?'server':'client',ns:address[2],file:address[3],id:address[2]+':'+address[3]}
    records.push({path:name,content:source,type:kind,stage:scriptStage,asset})
  }
  let walked=0
  function walk(abs,root){
    if(++walked>10000)fail('too_many_paths','请缩小检查范围')
    const stat=lstatSync(abs)
    if(stat.isSymbolicLink())fail('symlink','候选文件不跟随符号链接',{path:abs})
    if(stat.isDirectory()){
      if(path)fail('usage','--path 只适用于单个文件或标准输入')
      for(const name of readdirSync(abs).sort()){
        if(!name.startsWith('.')&&name!=='node_modules')walk(join(abs,name),root??abs)
      }
    }else if(stat.isFile()){
      if(root&&!pattern.test(abs))return
      if(stat.size>(abs.endsWith('.png')?8*1024*1024:MAX))fail('candidate_too_large','请缩小单个文件',{path:abs})
      add(path??diskName(abs,root),readFileSync(abs))
    }else fail('invalid_file','候选必须是普通文件',{path:abs})
  }
  if([files!==undefined,paths!==undefined,content!==undefined].filter(Boolean).length!==1)
    fail('usage','请提供文件列表、files 对象或 path 和 content')
  if(files!==undefined){
    if(!files||typeof files!=='object'||Array.isArray(files)||path)fail('usage','files 需要由相对路径映射到内容')
    for(const [name,value] of Object.entries(files))add(name,value)
  }else if(content!==undefined){
    if(!path)fail('missing_path','通过标准输入或内存提交的代码需要 --path')
    add(path,content)
  }else{
    if(!Array.isArray(paths)||path&&paths.length!==1)fail('usage','指定 --path 时只接受一个文件')
    for(const item of paths)walk(resolve(item))
  }
  if(!records.length)fail('empty_candidate','没有可检查的候选文件')
  return records
}
