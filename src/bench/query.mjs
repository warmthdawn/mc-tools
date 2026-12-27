import { fail } from '../common/cli.mjs'
import { allowed, required, argumentsFor, emit } from './args.mjs'

import extensions from '../../host/extensions/catalog.json' with {type:'json'}
import {openTransport} from './transport.mjs'

const page=['id','text','offset','limit']
const catalog={
  mods:page, packs:page, resource:['id','content']
}
const server={
  ...catalog,
  registry:page, entry:[...page,'registry','tag','mixins'], item:[...page,'tag','mixins'],
  block:[...page,'tag','mixins'], fluid:[...page,'tag','mixins'], tag:[...page,'registry','entry'],
  recipe:[...page,'cursor','details','mixins','input','output','type','serializer','unresolved'], functions:page, command:['text'],
}
const client={...catalog,item:['id','nbt'],bindings:page}
const viewer={recipe:['input','output','category','limit','offset']}
function scriptTopics(spec){
  return Object.fromEntries(spec.topics.map(topic=>[topic,[...page,
    ...(!spec.unstaged?.includes(topic)?['stage']:[]),...(topic==='members'?['of']:[])]]))
}
export const sources={server,client}
for(const [name,extension] of Object.entries(extensions)){
  if(extension.script)sources[name]=scriptTopics(extension.script)
  if(extension.viewer)sources[name]={recipe:[...viewer.recipe,...(extension.viewer.includeHidden?['includeHidden']:[])]}
}
function scriptRequest(engine,topic,a,spec){
  const topics=scriptTopics(spec)
  if(!Object.hasOwn(topics,topic))fail('bad_topic','未注册的脚本查询主题 '+topic)
  allowed(a,topics[topic])
  if(a.id!==undefined&&a.text!==undefined)fail('bad_filter','--id 与 --text 互斥')
  if(topic==='members')required(a,'of')
  if(a.stage!==undefined&&spec.stages&&!spec.stages.includes(a.stage))
    fail('bad_stage','--stage 可用 '+spec.stages.join(' '))
  return [engine+'.'+topic,a]
}
function viewerRequest(name,a){
  if(!a.input&&!a.output)fail('usage','查看器需要 --input 或 --output')
  for(const k of ['input','output'])if(typeof a[k]==='string'&&/^fluid:[^:]+:/.test(a[k]))a[k]={fluid:a[k].slice(6)}
  return ['recipes.find',{viewer:name,...a}]
}
const variantNames=['item','block','fluid']
const registry=name=>variantNames.includes(name)?'minecraft:'+name:name
export function queryRequest(source,topic,values={}){
  if(source==='session'&&!topic){allowed(values);return ['session.describe',{}]}
  if(!Object.hasOwn(sources,source)||!Object.hasOwn(sources[source],topic))
    fail('usage','用 mcquery 来源 主题 查询，见 mcquery --help')
  const a={...values},key=source+'.'+topic
  allowed(a,sources[source][topic])
  if(extensions[source]?.script)return scriptRequest(source,topic,a,extensions[source].script)
  if(extensions[source]?.viewer)return viewerRequest(source,a)
  if(source==='server'){
    if(topic==='recipe'){
      if(a.offset&&!a.cursor)fail('recipe_cursor_required','续查服务端配方请传 --cursor 和上一页的 nextCursor')
      if(a.unresolved!==undefined&&(a.details||!a.input&&!a.output&&!a.type&&!a.serializer||!a.unresolved))
        fail('bad_filter','--unresolved 需要保留原料、产物、类型或序列化器条件，不能和 --details 合用')
      if(a.details&&a.id&&Object.keys(a).every(k=>['id','details','mixins'].includes(k))){
        delete a.details
        return [key,a]
      }
      if(a.details&&a.limit>16)fail('bad_filter','批量配方详情每页最多 16 份，请用 --cursor 继续')
      if(!a.details)delete a.details
    }
    if([...variantNames,'recipe','entry','tag','registry'].includes(topic)){
      if(a.id&&a.text)fail('bad_filter','--id 与 --text 互斥')
      const kind=variantNames.includes(topic)?'entry':topic
      if(kind==='tag'||kind==='entry'){
        a.registry=registry(variantNames.includes(topic)?topic:a.registry??'item')
        if(a.tag!==undefined)a.tag=a.tag.replace(/^#/,'')
        if(kind==='tag'&&a.id)a.id=a.id.replace(/^#/,'')
      }
      return ['runtime.find',{kind,...a}]
    }
  }
  if(topic==='resource'||key==='client.item')required(a,'id')
  if(key==='client.bindings')return ['client.bindings',{}]
  return [key,a]
}
export function queryResult(source,topic,args,result){
  if(source==='session'){
    const {mode,protocol,minecraft,loader,loaderVersion,hostVersion,operations,recipeViewers,recipeReaders,screenReaders,scripts,plugins,hud,virtual,directory,hostReload,pid}=result
    return {mode,protocol,minecraft,loader,loaderVersion,hostVersion,operations,recipeViewers,recipeReaders,screenReaders,scripts,plugins,hud,virtual,directory,hostReload,pid}
  }
  if(source==='client'&&topic==='bindings'){
    const q=args.text?.toLowerCase(),offset=args.offset??0,limit=args.limit??16
    if(!Number.isInteger(limit)||limit<1||limit>128||!Number.isInteger(offset)||offset<0)fail('bad_filter','无效分页')
    const selected=result.rows.filter(r=>(!args.id||r.id===args.id)&&(!q||
      [r.id,r.label,r.category,r.categoryLabel,r.key].some(t=>t?.toLowerCase().includes(q))))
    const rows=selected.slice(offset,offset+limit).map(r=>({...r,sharedKey:r.key==='key.keyboard.unknown'?[]:
      result.rows.filter(x=>x.id!==r.id&&x.key===r.key).map(x=>({id:x.id,modifier:x.modifier,context:x.context}))}))
    return {...result,rows,total:selected.length,nextOffset:offset+limit<selected.length?offset+limit:null}
  }
  return result
}

// An unknown source must be advertised by the Host as a script adapter or a
// viewer. Never forward arbitrary strings as operations on another surface.
async function extended(call,name,topic,values,kind){
  if(typeof name!=='string'||typeof topic!=='string'||!/^[a-z][a-z0-9_]{0,47}$/.test(name)||!/^[a-z][a-z0-9_]{0,47}$/.test(topic))
    fail('usage','需要来源和查询主题')
  const info=await call('session.describe',{})
  const spec=info.scripts?.[name]
  if(kind!=='viewer'&&spec?.topics?.includes(topic)&&info.operations?.includes(name+'.'+topic))
    return call(...scriptRequest(name,topic,{...values},spec))
  if(kind!=='script'&&topic==='recipe'&&info.recipeViewers?.includes(name)){
    allowed(values,[...viewer.recipe,'includeHidden'])
    return call(...viewerRequest(name,{...values}))
  }
  fail('unsupported','当前 Host 没有注册该查询，请用 mcquery session 查看能力',{name,topic})
}

async function lookup(call,source,topic,a){
  if(source==='plugin'){
    if(!topic||!/^[a-z][a-z0-9_.-]*:[a-z][a-z0-9_./-]*$/.test(topic))fail('usage','mcquery plugin ID [--args JSON]')
    return call('plugin.query',{id:topic,params:a})
  }
  if(source&&source!=='session'&&!Object.hasOwn(sources,source))return extended(call,source,topic,a)
  const [op,args]=queryRequest(source,topic,a)
  const result=await call(op,args)
  // Allow the game thread to yield between sparse pages. Keep the cursor
  // visible if the per-call budget is exhausted or the result page is full.
  if(source==='server'&&topic==='recipe'&&result.offsetMode==='recipeIds'){
    const limit=args.limit??(args.details?4:16)
    let previous=args.offset??0
    for(let n=1;n<64 && result.rows.length<limit && result.nextOffset!=null;n++){
      const offset=result.nextOffset
      if(!Number.isInteger(offset)||offset<=previous)fail('invalid_cursor','Host 返回了重复的配方游标')
      const cursor=result.nextCursor
      if(typeof cursor!=='string'||!cursor)fail('invalid_cursor','Host 缺少配方续页凭据，请更新 Host 后重查')
      const next=await call(op,{...args,cursor,offset,limit:limit-result.rows.length})
      if(result.hostReload!==next.hostReload)fail('stale_query','查询期间数据已重载，请从头查询')
      previous=offset
      result.rows.push(...next.rows)
      result.nextOffset=next.nextOffset
      result.nextCursor=next.nextCursor??null
      result.scanned+=next.scanned
      result.skipped+=next.skipped
      result.partial||=next.partial
      for(const [key,count] of Object.entries(next.unresolved??{}))
        result.unresolved[key]=(result.unresolved[key]??0)+count
    }
  }
  return queryResult(source,topic,a,result)
}

export function queryClient(call){
  const query={session:()=>lookup(call,'session',undefined,{}),
    plugin:(id,params={})=>lookup(call,'plugin',id,params),
    script:(engine,topic,options={})=>extended(call,engine,topic,options,'script'),
    viewer:(name,options)=>extended(call,name,'recipe',options,'viewer')}
  for(const [source,topics] of Object.entries(sources)){
    query[source]={}
    for(const topic of Object.keys(topics))query[source][topic]=(a={})=>lookup(call,source,topic,a)
  }
  return query
}

export async function main(args){
  const keys=Object.values(sources).flatMap(table=>Object.values(table).flat())
  const parsed=argumentsFor(args,keys)
  if(parsed.help){
    if(args[0]==='server'&&args[1]==='recipe'){
      console.log([
        'mcquery server recipe [--session DIR]  查询当前服务端的配方管理器',
        '  --input ID    查用途，接受物品、#物品标签或 fluid:命名空间:路径',
        '  --output ID   查获取途径，接受物品或 fluid:命名空间:路径',
        '  --id ID | --text TEXT    精确 ID 或 ID 片段',
        '  --type ID  --serializer ID   限定类型和序列化器',
        '  --details   展开原料候选、产物和可用的概率，可和筛选条件合用',
        '  --unresolved REASON   保留筛选条件，单独列出因该原因无法判断的配方',
        '  --limit N  --cursor TOKEN   默认 16 条，详情默认 4 条。保留筛选条件并传回 nextCursor',
        '  --mixins   查看实现类上的 Mixin 标记',
        '  mcquery server recipe --input minecraft:oak_planks --output minecraft:stick --details',
        '  mcquery server recipe --input minecraft:oak_planks --unresolved opaque_ingredients',
        '组合检索看 relation，independent 只说明原料与产物分别命中。核对 partial、unresolved 和 nextCursor。'
      ].join('\n'))
      return
    }
    console.log('mcquery session | mcquery plugin ID [--args JSON] | mcquery SOURCE TOPIC [--session DIR] [--args JSON]\n')
    for(const [source,topics] of Object.entries(sources))console.log('  '+source+'  '+Object.keys(topics).join(' '))
    console.log([
      '','  mcquery server item --id minecraft:iron_ingot --mixins',
      '  mcquery server item --tag minecraft:planks                  标签的成员',
      '  mcquery server tag --registry item --entry minecraft:iron_ingot   物品所属标签',
      '  mcquery server tag --registry item --id minecraft:planks          标签本身',
      '  mcquery server recipe --output minecraft:stick --details        当前配方与原料候选',
      '  mcquery server recipe --input minecraft:oak_planks               当前用途和命中槽位',
      '  mcquery server recipe --input minecraft:oak_planks --unresolved opaque_ingredients',
      '  mcquery server recipe --id minecraft:bread --details',
      '  mcquery server recipe --input minecraft:wheat --output minecraft:bread',
      '  mcquery server recipe --type minecraft:crafting --serializer minecraft:crafting_shaped',
      '  mcquery jei recipe --output minecraft:bread',
      '  mcquery client item --id minecraft:iron_ingot',
      '  mcquery client bindings --text inventory',
      '  mcquery server resource --id minecraft:recipes/bread.json --content  # 1.20.1\n  mcquery server resource --id minecraft:recipe/bread.json --content   # 1.21.1',
      '  mcquery server command --text "give "',
      '  mcquery kubejs events --stage server --text recipes',
      '  mcquery kubejs members --of ServerEvents.recipes --id remove',
      '  mcquery kubejs recipe --id create:mixing',
      '  mcquery crt classes --text ItemStack',
      '  mcquery server recipe --help   查看指定来源和主题的参数',
    ].join('\n'))
    const words=args.filter(x=>!x.startsWith('-'))
    if(Object.hasOwn(sources,words[0])&&Object.hasOwn(sources[words[0]],words[1]))
      console.log('参数  '+sources[words[0]][words[1]].map(k=>'--'+k.replace(/[A-Z]/g,c=>'-'+c.toLowerCase())).join(' '))
    return
  }
  const {positionals:[source,topic,...extra],payload}=parsed
  if(extra.length)fail('usage','多余的位置参数 '+extra[0])
  let connection
  async function call(op,args){
    connection??=await openTransport(parsed.directory,{timeoutMs:parsed.timeoutMs})
    return connection.call(op,args)
  }
  try{emit(await lookup(call,source,topic,payload))}
  finally{connection?.close()}
}
