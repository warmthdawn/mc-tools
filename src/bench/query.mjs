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
  recipe:[...page,'details','mixins','input','output','type','serializer'], functions:page, command:['text'],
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
    if(topic==='recipe'&&a.details){required(a,'id');allowed(a,['id','details','mixins']);delete a.details;return [key,a]}
    if([...variantNames,'recipe','entry','tag','registry'].includes(topic)){
      delete a.details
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
    const {mode,protocol,minecraft,operations,recipeViewers,recipeReaders,scripts,hud,virtual,directory,hostReload,pid}=result
    return {mode,protocol,minecraft,operations,recipeViewers,recipeReaders,scripts,hud,virtual,directory,hostReload,pid}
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
  if(source&&source!=='session'&&!Object.hasOwn(sources,source))return extended(call,source,topic,a)
  const [op,args]=queryRequest(source,topic,a)
  const result=await call(op,args)
  // Allow the game thread to yield between sparse pages. Keep the cursor
  // visible if the per-call budget is exhausted or the result page is full.
  if(source==='server'&&topic==='recipe'&&result.offsetMode==='recipeIds'){
    const limit=args.limit??16
    let previous=args.offset??0
    for(let n=1;n<64 && result.rows.length<limit && result.nextOffset!=null;n++){
      const offset=result.nextOffset
      if(!Number.isInteger(offset)||offset<=previous)fail('invalid_cursor','Host 返回了重复的配方游标')
      const next=await call(op,{...args,offset,limit:limit-result.rows.length})
      if(result.hostReload!==next.hostReload)fail('stale_query','查询期间数据已重载，请从头查询')
      previous=offset
      result.rows.push(...next.rows)
      result.nextOffset=next.nextOffset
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
    console.log('mcquery session | mcquery SOURCE TOPIC [--session DIR] [--args JSON]\n')
    for(const [source,topics] of Object.entries(sources))console.log('  '+source+'  '+Object.keys(topics).join(' '))
    console.log([
      '','  mcquery server item --id minecraft:iron_ingot --mixins',
      '  mcquery server item --tag forge:ingots/iron                 标签的成员',
      '  mcquery server tag --registry item --entry minecraft:iron_ingot   物品所属标签',
      '  mcquery server tag --registry item --id forge:ingots/iron         标签本身',
      '  mcquery server recipe --id minecraft:bread --details',
      '  mcquery server recipe --input minecraft:stone --output minecraft:iron_ingot',
      '  mcquery server recipe --type minecraft:crafting --serializer minecraft:crafting_shaped',
      '  mcquery jei recipe --output minecraft:bread',
      '  mcquery client item --id minecraft:iron_ingot',
      '  mcquery client bindings --text 用途',
      '  mcquery server resource --id minecraft:recipes/bread.json --content',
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
