import {parseLocated} from './json.mjs'
import {candidates} from './files.mjs'
import {describeJson,checkPng,validId} from './resources.mjs'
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
  const files=candidates(options)
  const overlay=new Map()
  const cached=new Map()
  const symbols=new Map()
  let inlineDecodes=0
  const query=call&&queryClient(call)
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
    let location=()=>({})
    function report(code,message,extra={}){
      if(diagnostics.length>=64){result.truncated=true;return}
      diagnostics.push({path,severity:'error',code,message,...(extra.pointer?location(extra.pointer):{}),...extra})
    }
    const failed=()=>diagnostics.some(d=>d.severity==='error')
    async function checkRecipe(ref,body,type){
      const {line,column,lookup}=ref
      if(!body){
        skipped.push({check:'dev.recipe',reason:'dynamic_recipe',line,column})
        return
      }
      if(inlineDecodes>=64){
        skipped.push({check:'dev.recipe',reason:'inline_recipe_limit',line,column})
        return
      }
      inlineDecodes++
      const explicit=ref.recipeId
      const id=explicit===undefined?'mcbench:candidate_'+inlineDecodes:
        explicit.includes(':')?explicit:'minecraft:'+explicit
      if(id.length>512||!validId(id)||id.includes('..')){
        report('recipe_id','无法使用指定的配方 ID '+id,{line,column,lookup,stage:'resolve',severity:'warning'})
        return
      }
      // The JSON serializer tests a literal snapshot, before possible later script transformations.
      const text=JSON.stringify(type?{...body,type}:body)
      if(Buffer.byteLength(text)>524288){
        skipped.push({check:'dev.recipe',reason:'inline_recipe_too_large',line,column})
        return
      }
      try{
        const {diagnostics:issues=[],...meta}=await call('dev.recipe',{path,id,content:text})
        checks.push({...meta,context:'kubejs',line,column,id,syntheticId:explicit===undefined})
        for(const issue of issues)report('inline_recipe',issue.message,{
          line,column,lookup,stage:'resolve',severity:'warning',cause:issue.code,recipeId:id})
      }catch(e){
        if(!unavailable.has(e.code))throw e
        skipped.push({check:'dev.recipe',reason:e.code,line,column})
      }
    }
    async function resolveScript(refs){
      const bodies=new Map()
      for(const ref of refs){
        if(ref.inlineRecipe){bodies.set(ref,ref.inlineRecipe);delete ref.inlineRecipe}
      }
      for(const ref of refs){
        const {lookup,arity,line,column}=ref
        const {source,topic,args}=lookup
        if(source!=='kubejs'||!['events','members','recipe'].includes(topic))continue
        const key=JSON.stringify(lookup)
        if(!symbols.has(key)){
          if(symbols.size>=64){skipped.push({check:'kubejs.references',reason:'reference_limit'});break}
          try{symbols.set(key,await query.kubejs[topic](args))}
          catch(e){
            if(!unavailable.has(e.code)&&e.code!=='unknown_script_symbol')throw e
            symbols.set(key,{unavailable:e.code})
          }
        }
        const result=symbols.get(key)
        if(result.unavailable||result.partial){
          skipped.push({check:topic,reason:result.unavailable??'partial_lookup',id:args.id})
          continue
        }
        const rows=result.rows
        const detail={stage:'resolve',severity:'warning',line,column,lookup}
        if(!rows.length){
          const suggestions=(result.suggestions??[]).slice(0,3).map(id=>({id,lookup:{source,topic,args:{...args,id}}}))
          const hint=suggestions.length?'，相近名称有 '+suggestions.map(s=>s.id).join('、'):'，请确认阶段、别名或动态扩展'
          report('unresolved_symbol','当前阶段没有查到 '+args.id+hint,{...detail,suggestions})
          ref.resolved=false
          continue
        }
        ref.resolved=true
        if(result.nextOffset!=null){
          skipped.push({check:topic,reason:'additional_overloads',id:args.id})
          continue
        }
        if(topic==='events'&&rows[0].extra==='required'&&arity<2)
          report('event_selector','此事件还需要一个选择参数',detail)
        if(topic==='recipe'){
          if(arity===1&&rows[0].overloads?.some(v=>v.kind==='json'))
            await checkRecipe(ref,bodies.get(ref),args.id)
          const arities=rows[0].overloads?.map(v=>v.arity)??[]
          if(arities.length&&!arities.includes(arity))
            report('recipe_arity','该构造器登记的参数数量为 '+arities.join(', ')+'，实际收到 '+arity,{...detail,arities,arity})
        }
        if(topic==='members'){
          if(args.of==='ServerEvents.recipes'&&args.id==='custom'&&arity===1)
            await checkRecipe(ref,bodies.get(ref))
          const methods=rows.filter(m=>m.kind==='method')
          if(methods.length&&!methods.some(m=>m.parameters.length===arity||
              m.parameters.at(-1)?.varargs&&arity>=m.parameters.length-1)){
            const arities=[...new Set(methods.filter(m=>!m.parameters.at(-1)?.varargs).map(m=>m.parameters.length))].sort((a,b)=>a-b)
            const min=Math.min(...methods.filter(m=>m.parameters.at(-1)?.varargs).map(m=>m.parameters.length-1))
            const variadicFrom=Number.isFinite(min)?min:undefined
            const expected=[...arities,...(variadicFrom===undefined?[]:[min+'+'])].join(', ')
            report('member_arity',args.id+' 的公开重载参数数量为 '+expected+'，实际收到 '+arity,
              {...detail,arities,arity,variadicFrom})
          }
        }
      }
    }
    async function remote(name,args){
      if(!call){skipped.push({check:name,reason:'no_host'});return}
      try{
        const job=await call('dev.'+name,args)
        const {diagnostics:issues=[],...meta}=job
        checks.push(meta)
        if(name==='kubejs'){
          if(meta.references)await resolveScript(meta.references)
          if(meta.referencesUnavailable||meta.referencesTruncated){
            skipped.push({check:'kubejs.references',reason:meta.referencesTruncated?'reference_limit':'references_unavailable'})
            if(meta.referencesTruncated)result.truncated=true
          }
        }
        for(const d of issues)report(d.code,d.message,{...d,stage:job.stage})
        if(job.truncated)result.truncated=true
      }catch(e){
        if(!unavailable.has(e.code))throw e
        skipped.push({check:name,reason:e.code,message:e.message})
      }
    }
    if(asset&&!validId(asset.id))report('invalid_resource_path','命名空间或资源路径不合法 '+asset.id)
    if(type==='png'){
      try{result.dimensions=checkPng(content)}catch(e){report('png_format',e.message)}
      checks.push({source:'local.png',stage:'chunks',limits:['no_pixel_decode']})
    }else if(['kubejs','crt','mcfunction'].includes(type)){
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
                if(!unavailable.has(e.code))throw e
                found={unavailable:e.code}
              }
              cached.set(ref.id,found)
            }
            if(found.unavailable)skipped.push({check:'client.resource',id:ref.id,reason:found.unavailable})
            else if(!found.found)report('missing_resource','找不到资源 '+ref.id,{pointer:ref.pointer,
              lookup:{source:'client',topic:'resource',id:ref.id}})
            else resolved.push({...ref,source:'client.resourceManager',pack:found.selected})
          }
          checks.push({source:'resource.references',stage:'resolve',refs:resolved.slice(0,64),total:refs.length})
          if(resolved.length>64)result.truncated=true
        }
      }
    }else skipped.push({check:'type',reason:'unsupported_type'})
    const unconfirmed=diagnostics.some(d=>d.severity==='warning'&&d.stage==='resolve')
    result.status=failed()?'failed':!checks.length?'unsupported':skipped.length||unconfirmed?'partial':'passed'
    results.push(result)
  }
  const status=overall(results.map(f=>f.status))
  return {ok:status==='passed',status,skipped:results.reduce((n,f)=>n+f.skipped.length,0),files:results,
    warnings:results.reduce((n,f)=>n+f.diagnostics.filter(d=>d.severity==='warning').length,0),
    errors:results.reduce((count,f)=>count+f.diagnostics.filter(x=>x.severity==='error').length,0)}
}
export function devClient(call){return {check:options=>checkCandidates(options,call)}}
