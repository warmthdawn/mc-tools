import { resolve, join } from 'node:path'
import { existsSync, lstatSync, readdirSync } from 'node:fs'
import { compiler, gameLibraries, gameTarget, mappings, minecraftHome } from './runtime.mjs'
import { fail, integer, parse } from '../common/cli.mjs'

const help = `mcjava OP SYMBOL [JAR|DIR ...] [--game] [--mapped] [--json]
  class        查精确类名、来源 JAR 和父类
  members      列类成员，或按 Owner#name、Owner#name()V、Owner#field:I 缩小
  refs         类型引用、调用、字段读写和方法句柄
  callers      只列方法调用和方法句柄
  parents      沿当前 JAR 集合追踪父类和接口
  children     在指定 JAR 集合中查直接及间接子类型
  overrides    子类型中同签名的实例方法，需指定 Owner#name
  annotations  查询类或成员上的注解和值
  mixins       按目标类查询 @Mixin
  map          查本机的 named / SRG / obf 别名

  --pack DIR       相对路径基准，默认 MC_PACK 或当前目录。未传 JAR 时扫描 mods/
  --nested         扫描内嵌 JAR，返回可交给 mcdecomp 的路径\n  --game           追加当前实例对应的 Forge 1.20.1 或 NeoForge 1.21.1 游戏类
  --mapped         使用本地对应游戏版本的映射解析目标符号
  --mc-home DIR    指定含 libraries 的游戏共享目录
  --mappings FILE  使用指定映射表，也可设置 MC_MAPPINGS
  --namespace NS   目标字节码使用 srg（默认）、named 或 obf
  --mixins         class 结果附上静态 @Mixin 声明及证据来源\n  --inherited      refs/callers 也匹配子类作为符号所有者的引用
  --offset N --limit N    分页，默认 50 条
  mcjava callers 'ItemStack#getCount()I' mods/example.jar --mapped --limit 3
  mcjava class demo.Example --json`

export function jarsIn(paths,pack) {
  const jars=new Set()
  for(const path of paths) {
    const full=resolve(pack,path), stat=lstatSync(full)
    if(stat.isDirectory()){
      for(const entry of readdirSync(full,{withFileTypes:true}).sort((a,b)=>a.name.localeCompare(b.name))) {
        if(entry.isFile() && /\.jar$/i.test(entry.name))jars.add(join(full,entry.name))
      }
    }else if(stat.isFile())jars.add(full)
    else fail('invalid_archive','请选择普通 JAR 或目录 '+full)
  }
  return [...jars]
}

export const navigationOps=['class','members','refs','callers','parents','children','overrides','annotations','mixins','map']
export function navigate(op,query,paths=[],opts={}){
  if(!navigationOps.includes(op)||!query) fail('usage','请用 mcjava --help 查看操作和符号格式')
  if(['class','parents','children','mixins'].includes(op)&&query.includes('#'))fail('usage',op+' 需要类名')
  if(['callers','overrides'].includes(op)&&!query.includes('#'))fail('usage',op+' 需要 Owner#member')
  if(opts.mixins && op!=='class')fail('usage','--mixins 只用于 class')
  if(opts.inherited && !['callers','refs'].includes(op))fail('usage','--inherited 只用于 callers 和 refs')
  const home=minecraftHome(opts), pack=resolve(opts.pack||process.env.MC_PACK||'.')
  if(op==='map' && (paths.length||opts.game))fail('usage','map 不接受 JAR 或 --game')
  const autoMap=(op==='map'||opts.mapped)&&!opts.mappings&&!process.env.MC_MAPPINGS
  const target=opts.game||autoMap?gameTarget(pack):undefined
  const neo=target?.loader==='neoforge'
  const namespace=opts.namespace||(neo?'named':'srg')
  if(!['named','srg','obf'].includes(namespace)||neo&&autoMap&&namespace==='srg')fail('usage','无效的 --namespace')
  const jars=op==='map'?[]:jarsIn(paths.length||opts.game?paths:['mods'],pack)
  const game=opts.game?gameLibraries(home,target):null
  for(const path of game?.jars??[]){
    if(!existsSync(path))fail('game_jar_missing','找不到 '+path)
    if(!jars.includes(path))jars.push(path)
  }
  const shadowed=game?.shadowed
  const mapping=op==='map'||opts.mapped||opts.mappings||process.env.MC_MAPPINGS?mappings(opts,home,target):null
  const limit=integer(opts.limit??50,'--limit',1,10000), offset=integer(opts.offset??0,'--offset')
  const run=compiler(home,['Names','Navigator'],['asm','commons','tree','gson'])
  const result=JSON.parse(run('Navigator',[],{input:JSON.stringify({op,query,jars,namespace,shadowed,
    mapping,limit,offset,nested:Boolean(opts.nested),inherited:Boolean(opts.inherited)})}))
  if(neo && autoMap && op==='map')for(const row of result.rows)delete row.srg
  if(opts.mixins && result.rows.length){
    const mix=JSON.parse(run('Navigator',[],{input:JSON.stringify({
      op:'mixins',query,jars,namespace,shadowed,mapping,nested:Boolean(opts.nested),limit:10000,offset:0
    })}))
    const byTarget=new Map()
    for(const row of mix.rows){
      const {targets=[],value=[]}=row.annotation.values
      for(const target of [...targets,...value]){
        const owner=target.replace(/^L(.+);$/,'$1').replaceAll('.','/')
        if(!byTarget.has(owner))byTarget.set(owner,new Set())
        byTarget.get(owner).add(row.owner.replaceAll('/','.'))
      }
    }
    for(const row of result.rows){
      row.mixedBy=[...byTarget.get(row.owner)??[]].sort()
      row.mixinEvidence='declared'
      if(!mix.complete)row.mixinsPartial=true
    }
    result.issues.push(...mix.issues)
    result.errors+=mix.errors
    result.complete&&=mix.complete
    result.ok&&=mix.ok
  }
  return {...result,nextOffset:result.nextOffset??null,scope:op==='map'?{mapping,target}:{target,directories:'top-level',jars:jars.length,nested:!!opts.nested,
    mapped:!!mapping,inherited:!!opts.inherited}}
}

function asText(row) {
  if(row.named)return ['named','srg','obf'].filter(ns=>row[ns]).map(ns=>{
    const k=row[ns]
    return ns+'='+k.owner.replaceAll('/','.')+(k.name?'#'+k.name+(row.kind==='F'?':':'')+k.descriptor:'')
  }).join('  ')
  const loc=row.path+(row.line?':'+row.line:'')
  const extras=[row.mixedBy?'mixedBy ('+row.mixinEvidence+') '+(row.mixedBy.join(', ')||'[]'):null,row.super,...(row.interfaces||[]),row.ancestor,row.annotation?JSON.stringify(row.annotation):null].filter(Boolean)
  return [loc,row.kind,row.caller?row.caller+' →':null,row.symbol||row.owner, ...extras].filter(Boolean).join('  ')
}
export function main(args){
  const {values:o,positionals:[op,query,...paths]}=parse(args,
    ['mc-home','pack','namespace','mappings','limit','offset'],['game','mapped','inherited','mixins','nested'])
  if(o.help){console.log(help);return}
  const result=navigate(op,query,paths,o)
  if(o.json)console.log(JSON.stringify(result))
  else{
    for(const row of result.rows)console.log(asText(row))
    if(result.skippedNested)console.error('mcjava: 跳过 '+result.skippedNested+' 个内嵌 JAR，'+(o.nested?'已达深度上限':'需要时加 --nested'))
    if(result.limited)console.error('还有结果，继续用 --offset '+result.nextOffset)
    for(const message of result.issues)console.error('mcjava: '+message)
  }
  return !result.ok?2:result.rows.length?0:1
}
