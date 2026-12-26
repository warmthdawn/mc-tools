import {lstatSync,readFileSync,readdirSync} from 'node:fs'
import {basename,join,relative,resolve} from 'node:path'
import {fail} from '../common/cli.mjs'
import extensions from '../../host/extensions/catalog.json' with {type:'json'}

export const scripts=Object.fromEntries(Object.entries(extensions).filter(([,v])=>v.script).map(([k,v])=>[k,v.script]))
export const builtinTypes=['mcfunction','png','resource','data','json','unknown']

const MAX=524288
const pattern=/\.(?:mcfunction|json|mcmeta|png)$/i
function logical(name){
  const normalized=name.replaceAll('\\','/').replace(/^(?:\.\/)+/,'')
  if(!normalized||normalized.length>1024||normalized.startsWith('/')||/^[a-z]:/i.test(normalized)||
    normalized.split('/').some(x=>!x||x==='.'||x==='..')||/[\u0000-\u001f]/.test(normalized))
    fail('invalid_path','需要相对于整合包或数据包的候选路径',{path:name})
  return normalized
}
function diskName(abs,base,root,roots){
  const rel=relative(base,abs).replaceAll('\\','/')
  if(rel!=='..'&&!rel.startsWith('../'))return rel
  // Absolute selections outside the pack still have an explicit diskPath.
  const parts=abs.replaceAll('\\','/').split('/')
  const i=parts.findIndex(n=>roots.has(n))
  return i>=0?parts.slice(i).join('/'):root?relative(root,abs):basename(abs)
}
function resource(name){
  // A loader may nest a real data pack below another directory called data.
  // Stop at the first recognized resource tree so e.g. recipes/data/ stays intact.
  const found=name.match(/(?:^|\/)(data)\/([^/]+)\/((?:recipes?|tags|functions?)\/.+)$/)
    ??name.match(/(?:^|\/)(assets)\/([^/]+)\/((?:lang|models|blockstates|textures)\/.+)$/)
    ??name.match(/^(?:.*\/)?(assets|data)\/([^/]+)\/(.+)$/)
  if(!found)return
  const [,tree,ns,file]=found
  return {side:tree==='data'?'server':'client',ns,file,id:ns+':'+file}
}
export function candidates({files,paths,path,content,type,stage,pack}={},engines=scripts){
  const base=resolve(pack??process.env.MC_PACK??'.')
  const profiles=Object.entries(engines)
  const scriptFor=name=>profiles.find(([,v])=>v.suffix&&name.endsWith(v.suffix))?.[0]
  const roots=new Set(['assets','data',...Object.values(engines).map(v=>v.root).filter(Boolean)])
  const records=[],seen=new Set()
  let total=0
  function add(raw,value,diskPath){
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
    const asset=resource(name)
    const kind=type??scriptFor(name)??(
      name.endsWith('.mcfunction')?'mcfunction':name.endsWith('.png')?'png':
      name.endsWith('.mcmeta')||asset?.side==='client'?'resource':asset?.side==='server'?'data':
      name.endsWith('.json')?'json':'unknown')
    const script=Object.hasOwn(engines,kind)?engines[kind]:undefined
    if(!script&&!builtinTypes.includes(kind))fail('bad_type','未知类型 '+kind)
    const directories=name.split('/').slice(0,-1)
    const inferred=script?.stageDirectory&&script.stages?.find(key=>directories.includes(key+script.stageDirectory))
    const scriptStage=script?stage??inferred??script.defaultStage:undefined
    if(script?.stages&&!script.stages.includes(scriptStage))fail('bad_stage','脚本阶段无效')
    records.push({path:name,diskPath,content:source,type:kind,stage:scriptStage,asset})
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
      if(root&&!pattern.test(abs)&&!scriptFor(abs))return
      if(stat.size>(abs.endsWith('.png')?8*1024*1024:MAX))fail('candidate_too_large','请缩小单个文件',{path:abs})
      add(path??diskName(abs,base,root,roots),readFileSync(abs),abs)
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
    for(const item of paths)walk(resolve(base,item))
  }
  if(!records.length)fail('empty_candidate','没有可检查的候选文件')
  return records
}
