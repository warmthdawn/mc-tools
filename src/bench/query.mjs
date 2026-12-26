import { fail } from '../common/cli.mjs'
import { allowed, required, argumentsFor, request, emit } from './args.mjs'

const page=['id','text','offset','limit']
const catalog={
  mods:page, packs:page, resource:['id']
}
const server={
  ...catalog,
  registry:page, entry:[...page,'registry','tag','mixins'], item:[...page,'tag','mixins'],
  block:[...page,'tag','mixins'], fluid:[...page,'tag','mixins'], tag:[...page,'registry','entry'],
  recipe:[...page,'details','mixins','input','output','type','serializer'], functions:page, command:['text'],
}
const client={...catalog,item:['id','nbt'],bindings:page}
const viewer={recipe:['input','output','category','limit','offset']}
const scoped=[...page,'stage']
const members=[...scoped,'of']
const kubejs={events:scoped,globals:scoped,scripts:scoped,members,recipe:page}
const crt={loaders:page,brackets:scoped,classes:scoped,globals:scoped,members}
export const sources={server,client,kubejs,crt,jei:{recipe:[...viewer.recipe,'includeHidden']},emi:viewer}
const variantNames=['item','block','fluid']
const registry=name=>variantNames.includes(name)?'minecraft:'+name:name
export function queryRequest(source,topic,values={}){
  if(source==='session'&&!topic){allowed(values);return ['session.describe',{}]}
  if(!Object.hasOwn(sources,source)||!Object.hasOwn(sources[source],topic))
    fail('usage','用 mcquery 来源 主题 查询，见 mcquery --help')
  const a={...values},key=source+'.'+topic
  allowed(a,sources[source][topic])
  if(source==='kubejs'||source==='crt'){
    if(a.id!==undefined&&a.text!==undefined)fail('bad_filter','--id 与 --text 互斥')
    if(topic==='members')required(a,'of')
    if(source==='kubejs'&&a.stage!==undefined&&!['startup','server','client'].includes(a.stage))
      fail('bad_stage','--stage 应使用 startup、server 或 client')
    return [key,a]
  }
  if(source==='jei'||source==='emi'){
    if(!a.input&&!a.output)fail('usage','查看器需要 --input 或 --output')
    for(const k of ['input','output'])if(typeof a[k]==='string'&&a[k].startsWith('fluid:'))a[k]={fluid:a[k].slice(6)}
    return ['recipes.find',{viewer:source,...a}]
  }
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
    const {mode,protocol,minecraft,operations,recipeViewers,hud,virtual}=result
    return {mode,protocol,minecraft,operations,recipeViewers,hud,virtual}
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

export function queryClient(call){
  const query={session:async()=>queryResult('session',null,{},await call('session.describe',{}))}
  for(const [source,topics] of Object.entries(sources)){
    query[source]={}
    for(const topic of Object.keys(topics))query[source][topic]=async (a={})=>{
      const result=await call(...queryRequest(source,topic,a))
      return queryResult(source,topic,a,result)
    }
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
      '  mcquery server resource --id minecraft:recipes/bread.json',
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
  const result=await request(parsed,...queryRequest(source,topic,payload))
  emit(queryResult(source,topic,payload,result))
}
