import {validId} from '../../../src/dev/resources.mjs'

// Resolve the adapter's literal references against the active script scope.
export async function resolveReferences({meta,call,query,batch,path,checks,skipped,report,unavailable}){
  const {symbols}=batch
  async function checkRecipe(ref,body,type){
    const {line,column,lookup}=ref
    if(!body){
      skipped.push({check:'dev.recipe',reason:'dynamic_recipe',line,column})
      return
    }
    if(batch.inlineDecodes>=64){
      skipped.push({check:'dev.recipe',reason:'inline_recipe_limit',line,column})
      return
    }
    batch.inlineDecodes++
    const explicit=ref.recipeId
    const id=explicit===undefined?'mcbench:candidate_'+batch.inlineDecodes:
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
  if(meta.references)await resolveScript(meta.references)
}
