import {parseLocated} from '../common/json.mjs'
import {candidates,builtinTypes,scripts} from './files.mjs'
import {describeJson,checkPng,validId} from './resources.mjs'
import extensions from '../../host/extensions/catalog.json' with {type:'json'}
import {queryClient} from '../bench/query.mjs'
import {fail} from '../common/cli.mjs'

const unavailable=new Set(['unsupported','client_required','no_local_world','script_adapter_unavailable',
  'unknown_script_loader','script_scope_unavailable','server_stage_required'])
function overall(statuses){
  if(statuses.includes('failed'))return 'failed'
  if(statuses.every(s=>s==='unsupported'))return 'unsupported'
  return statuses.every(s=>s==='passed')?'passed':'partial'
}
export async function checkCandidates(options,call){
  const query=call&&queryClient(call)
  let engines=scripts
  let session
  const type=options.type
  if(type&&!builtinTypes.includes(type)&&!Object.hasOwn(scripts,type)&&query){
    const info=session=await query.session()
    if(/^[a-z][a-z0-9_]{0,47}$/.test(type)&&Object.hasOwn(info.scripts??{},type)&&info.operations?.includes('dev.'+type))
      engines={...scripts,[type]:info.scripts[type]}
  }
  const files=candidates(options,engines)
  const overlay=new Map()
  const cached=new Map()
  const batch={symbols:new Map(),inlineDecodes:0}
  for(const f of files)if(f.asset){
    const key=f.asset.side+':'+f.asset.id
    if(overlay.has(key))fail('duplicate_resource','一批候选内的资源 ID 重复 '+key)
    overlay.set(key,f.path)
  }
  const results=[]
  for(const f of files){
    const {path,type,stage,asset,content}=f
    const diagnostics=[],checks=[],skipped=[]
    const result={path,type,stage,checks,skipped,diagnostics}
    if(f.diskPath)result.diskPath=f.diskPath
    if(asset)result.resourceId=asset.id
    let location=()=>({})
    function report(code,message,extra={}){
      if(diagnostics.length>=64){result.truncated=true;return}
      diagnostics.push({path,severity:'error',code,message,...(extra.pointer?location(extra.pointer):{}),...extra})
    }
    const failed=()=>diagnostics.some(d=>d.severity==='error')
    async function remote(name,args){
      if(!call){skipped.push({check:name,reason:'no_host'});return}
      try{
        const job=await call('dev.'+name,args)
        const {diagnostics:issues=[],...meta}=job
        checks.push(meta)
        // Preserve primary diagnostics before a follow-up lookup can fail or
        // use the file's remaining diagnostic budget for advisory warnings.
        for(const d of issues)report(d.code,d.message,{...d,stage:job.stage})
        if(job.truncated)result.truncated=true
        if(meta.referencesUnavailable||meta.referencesTruncated){
          skipped.push({check:name+'.references',reason:meta.referencesTruncated?'reference_limit':'references_unavailable'})
          if(meta.referencesTruncated)result.truncated=true
        }
        // Only a bundled checker declared by this repository can run locally.
        // Runtime descriptors are data, never module paths.
        if(Object.hasOwn(extensions,name)&&extensions[name].script?.checker){
          const {resolveReferences}=await import('../../host/extensions/'+name+'/check.mjs')
          await resolveReferences({meta,call,query,batch,path,checks,skipped,report,unavailable})
        }
      }catch(e){
        if(e.code==='driver_error'){
          skipped.push({check:e.detail?.op??name,reason:e.code,kind:e.detail?.kind,message:e.message})
          return
        }
        if(!unavailable.has(e.code))throw e
        skipped.push({check:name,reason:e.code,message:e.message})
      }
    }
    if(asset&&!validId(asset.id))report('invalid_resource_path','命名空间或资源路径不合法 '+asset.id)
    // A command or tag can parse successfully under a directory the pack loader ignores.
    // Leave mod-defined registries and loose snippets to their own loaders.
    if(query&&asset?.side==='server'){
      const folder=type==='mcfunction'?asset.file.match(/^(function)s?\//):
        type==='data'?asset.file.match(/^tags\/(item|block|entity_type|fluid|game_event|function)s?\//):null
      if(folder){
        session??=await query.session()
        const mc=session.minecraft
        if(mc==='1.20.1'||mc==='1.21.1'){
          const expected=(type==='data'?'tags/':'')+folder[1]+(mc==='1.20.1'?'s/':'/')
          if(folder[0]!==expected)report(type==='data'?'tag_layout':'function_layout',
            'Minecraft '+mc+' 读取 data/'+asset.ns+'/'+expected+' 下的文件')
        }
      }
    }
    if(type==='png'){
      try{result.dimensions=checkPng(content)}catch(e){report('png_format',e.message)}
      checks.push({source:'local.png',stage:'chunks',limits:['no_pixel_decode']})
    }else if(Object.hasOwn(engines,type)||type==='mcfunction'){
      await remote(type==='mcfunction'?'function':type,{path,content,stage})
    }else if(['resource','json','data'].includes(type)){
      const parsed=parseLocated(content,report)
      const {object}=parsed
      location=parsed.location
      checks.push({source:'local.json',stage:'parse'})
      if(!failed()){
        const {op,id,refs}=describeJson(f,object,report)
        if(op&&!failed())await remote(op,{path,content,id})
        if(refs.length){
          const resolved=[]
          for(const ref of refs){
            const candidate=overlay.get('client:'+ref.id)
            if(candidate){resolved.push({...ref,source:'candidate',path:candidate});continue}
            if(!call||!cached.has(ref.id)&&cached.size>=128){
              skipped.push({check:'client.resource',id:ref.id,reason:!call?'no_host':'reference_limit'})
              if(skipped.length>=64){result.truncated=true;break}
              continue
            }
            let found=cached.get(ref.id)
            if(!found){
              try{found=await call('client.resource',{id:ref.id})}
              catch(e){
                if(e.code==='driver_error')found={unavailable:e.code,kind:e.detail?.kind,message:e.message}
                else if(unavailable.has(e.code))found={unavailable:e.code}
                else throw e
              }
              cached.set(ref.id,found)
            }
            if(found.unavailable)skipped.push({check:'client.resource',id:ref.id,reason:found.unavailable,
              kind:found.kind,message:found.message})
            else if(!found.found)report('missing_resource','找不到资源 '+ref.id,{pointer:ref.pointer,
              lookup:{source:'client',topic:'resource',id:ref.id}})
            else resolved.push({...ref,source:'client.resourceManager',pack:found.selected})
          }
          checks.push({source:'resource.references',stage:'resolve',refs:resolved.slice(0,64),total:refs.length})
          if(resolved.length>64)result.truncated=true
        }
      }
    }else skipped.push({check:'type',reason:'unsupported_type'})
    const unsupported=!checks.length&&!skipped.some(s=>s.reason==='driver_error')
    const incomplete=skipped.length||diagnostics.some(d=>d.severity==='warning')||result.truncated
    result.status=failed()?'failed':unsupported?'unsupported':incomplete?'partial':'passed'
    results.push(result)
  }
  const status=overall(results.map(f=>f.status))
  if(options.details===false)for(const f of results)f.checks=compact(f.checks)
  return {ok:status==='passed',status,skipped:results.reduce((n,f)=>n+f.skipped.length,0),files:results,
    warnings:results.reduce((n,f)=>n+f.diagnostics.filter(d=>d.severity==='warning').length,0),
    errors:results.reduce((count,f)=>count+f.diagnostics.filter(x=>x.severity==='error').length,0)}
}
export function devClient(call){return {check:options=>checkCandidates(options,call)}}

function compact(checks){
  const groups=new Map()
  for(const {source,stage,limits,context,references,refs,total} of checks){
    const key=JSON.stringify([source,stage,context,limits])
    if(!groups.has(key))groups.set(key,{source,stage,context,limits,count:0})
    const row=groups.get(key)
    row.count++
    const n=total??references?.length??refs?.length
    if(n!=null)row.references=(row.references??0)+n
  }
  return [...groups.values()]
}
