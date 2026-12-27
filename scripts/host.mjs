import { join, resolve, delimiter, dirname, basename } from 'node:path'
import { existsSync, mkdirSync, mkdtempDisposableSync, readFileSync, readdirSync, writeFileSync, cpSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { fail,cli,parse } from '../src/common/cli.mjs'
import { root,build,dependency,gameJar,execute,jdk,minecraftHome } from '../src/java/runtime.mjs'
import { archive,MiB } from '../src/rg/archive.mjs'
import extensions from '../host/extensions/catalog.json' with {type:'json'}

import pkg from '../package.json' with {type:'json'}
import { recordBuild } from './release.mjs'

const host=join(root,'host')
const resources=join(host,'resources')

export function libraries(home,revision){
  const lib=join(home,'libraries')
  const forgeBase=join(lib,'net/minecraftforge')
  const installed=readdirSync(join(forgeBase,'forge')).filter(x=>/^1\.20\.1-47\./.test(x))
    .sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))
  const forge=revision?'1.20.1-'+revision:installed[0]
  if(!installed.includes(forge))fail('forge_missing','需要已安装的 Forge 1.20.1 和 --mc-home 共享目录')
  const vanilla=readFileSync(join(host,'vanilla-1.20.1.txt'),'utf8').trim().split(/\r?\n/).map(s=>join(lib,s))
  const game=gameJar(home)
  const artifacts=['forge','fmlcore','javafmllanguage','fmlloader'].map(name=>join(forgeBase,name,forge,name+'-'+forge))
  const other=[
    'net/minecraftforge/mergetool/1.1.5/mergetool-1.1.5-api.jar',
    'net/minecraftforge/eventbus/6.2.33/eventbus-6.2.33.jar',
    'net/minecraftforge/forgespi/7.0.1/forgespi-7.0.1.jar',
    'org/apache/maven/maven-artifact/3.8.5/maven-artifact-3.8.5.jar',
    'org/spongepowered/mixin/0.8.5/mixin-0.8.5.jar',
    'org/lwjgl/lwjgl/3.3.1/lwjgl-3.3.1.jar',
    'org/lwjgl/lwjgl-glfw/3.3.1/lwjgl-glfw-3.3.1.jar'
  ].map(p=>join(lib,p))
  const extra=game.replace(/-srg\.jar$/,'-extra.jar')
  const compile=[artifacts[0]+'-client.jar',artifacts[0]+'-universal.jar',game,
    ...artifacts.slice(1).map(p=>p+'.jar'),...other,...vanilla]
  for(const p of compile) if(!existsSync(p))fail('library_missing','缺少 '+p)
  return {compile,game,vanilla:[game,extra,...vanilla],forge}
}
export function compileJava(sources,cp,dir){
  mkdirSync(dir,{recursive:true})
  execute(jdk('javac'),['-encoding','UTF-8','--release','17','-proc:none','-cp',cp.join(delimiter),'-d',dir,...sources])
}
export function jar(dir,dest,manifest){
  const params=manifest?['--manifest',manifest]:[]
  execute(jdk('jar'),['--create','--file',dest,'--date=2026-01-01T00:00:00Z',...params,'-C',dir,'.'])
}

function compileInputs(pack,selected){
  const ids=new Set()
  for(const name of selected){
    if(!Object.hasOwn(extensions,name))fail('usage','未知扩展 '+name)
    for(const id of Object.keys(extensions[name].requires))ids.add(id)
  }
  const raw=execute(process.execPath,[join(root,'bin/mcenv'),'mods','-C',pack,'--loader','forge','--limit','10000',
    ...[...ids].flatMap(id=>['--id',id])])
  const inventory=JSON.parse(raw)
  if(inventory.nextOffset!==null)fail('too_many_mods','实例包含过多同名模组')
  const files=new Map()
  for(const id of ids){
    const matches=inventory.rows.filter(row=>Object.hasOwn(row.ids,id))
    if(matches.length!==1)fail('mod_jar_required','需要唯一的 '+id+' 模组声明，请用 mcenv mods --id '+id+' 核对',
      {files:matches.map(r=>r.file)})
    files.set(id,{path:join(pack,matches[0].file),version:matches[0].ids[id]})
  }
  return files
}
function buildExtension(mod,files,classes,cp,temp){
  const {requires:dependencies,side,compileBundled=[],optionalClient}=extensions[mod]
  const inputs=[...new Set(Object.keys(dependencies).map(id=>files.get(id).path))]
  const deps=[classes,...cp,...inputs]
  if(compileBundled.length){
    let budget=128*MiB
    for(const e of archive(inputs[0],message=>{throw Error(message)})){
      if(!e.name.endsWith('.jar')||!compileBundled.some(prefix=>e.name.startsWith('META-INF/jarjar/'+prefix)))continue
      if(e.size>32*MiB || (budget-=e.size)<0)fail('file_limit','超出内嵌编译依赖读取上限')
      const local=join(temp,mod+'-'+deps.length+'.jar')
      writeFileSync(local,e.read())
      deps.push(local)
    }
  }
  const dir=join(temp,mod)
  const src=join(host,'extensions',mod)
  const optional=optionalClient&&join(src,optionalClient)
  compileJava(sources(src).filter(f=>f!==optional),deps,dir)
  if(optional){
    // Never publish half-compiled client classes with the independent reader.
    const client=join(temp,mod+'-client')
    try{
      compileJava([optional],[dir,...deps],client)
      cpSync(client,dir,{recursive:true})
    }catch(error){
      if(error.code!=='process_failed'||error.detail?.exitCode!==1)throw error
      console.error(mod+' 跳过可选客户端功能 '+optionalClient+'，保留独立读取器。\n'+error.message)
    }
  }
  const meta=join(dir,'META-INF/mods.toml')
  mkdirSync(dirname(meta))
  const id='mcbench_'+mod
  const toml=['modLoader="javafml"','loaderVersion="[47,48)"','license="All Rights Reserved"',
    '[[mods]]','modId="'+id+'"','version="'+pkg.version+'"','displayName="MC Bench '+mod+'"','displayTest="IGNORE_ALL_VERSION"']
  const requires=[['minecraft','[1.20.1]'],['mcbench','['+pkg.version+']'],...Object.entries(dependencies)]
  for(const [key,range] of requires){
    let v=range
    if(range==='installed'){
      const version=files.get(key).version
      if(typeof version!=='string'||!/^[a-zA-Z0-9._+-]{1,128}$/.test(version))
        fail('mod_version_required','需要可写入扩展依赖范围的目标模组版本',{id:key,version})
      v='['+version+']'
    }
    toml.push('[[dependencies.'+id+']]','modId="'+key+'"','mandatory=true','versionRange="'+v+'"',
      'ordering="AFTER"','side="'+side+'"')
  }
  writeFileSync(meta,toml.join('\n')+'\n')
  const script=extensions[mod].script
  if(script)writeFileSync(join(dirname(meta),'mcbench.'+mod+'.json'),JSON.stringify(script))
  jar(dir,join(build,'mcbench-'+mod+'.jar'))
  const compiledAgainst=Object.fromEntries(Object.keys(dependencies).map(key=>[key,files.get(key).version]))
  const requiresMods=Object.fromEntries(Object.entries(dependencies).map(([key,spec])=>
    [key,spec==='installed'?'['+compiledAgainst[key]+']':spec]))
  recordBuild('mcbench-'+mod+'.jar',{id,loader:'forge',minecraft:'1.20.1',side,requires:requiresMods,compiledAgainst,
    ...(optional?{clientReader:existsSync(join(dir,'dev','mcbench'+mod,optionalClient.replace('.java','.class')))}:{})})
  console.log('mcbench-'+mod+'.jar  '+Object.keys(dependencies).join(', '))
}
function sources(dir){
  return readdirSync(dir,{recursive:true}).filter(p=>p.endsWith('.java')).sort().map(p=>join(dir,p))
}
function buildInput(home,tmp){
  const dir=join(host,'input')
  const asm=dependency('asm',home,true)
  const device=join(tmp,'input-device')
  compileJava(sources(join(dir,'device')),[],device)
  jar(device,join(build,'mcbench-device.jar'))
  const agent=join(tmp,'input-agent')
  compileJava(sources(join(dir,'agent')),[asm],agent)
  const manifest=join(tmp,'agent.mf')
  writeFileSync(manifest,'Manifest-Version: 1.0\nPremain-Class: dev.mcbenchinput.Agent\nBoot-Class-Path: mcbench-device.jar\n\n')
  jar(agent,join(build,'mcbench-input.jar'),manifest)
  recordBuild('mcbench-device.jar',{role:'virtual-device'})
  recordBuild('mcbench-input.jar',{role:'virtual-agent'})
  console.log('mcbench-input.jar  + mcbench-device.jar')
}
function buildPlugins(home,tmp){
  // Only startup transforms need the isolated agent and ASM.
  const deps=['gson','asm','commons','tree','analysis','util'].map(key=>dependency(key,home,true))
  const dir=join(tmp,'plugins')
  compileJava([...sources(join(host,'plugins')),...sources(join(host,'bridge'))],deps,dir)
  writeFileSync(join(dir,'mcbench-libs.txt'),deps.map(p=>basename(p)).join('\n')+'\n')
  const manifest=join(tmp,'plugins.mf')
  writeFileSync(manifest,'Manifest-Version: 1.0\nPremain-Class: dev.mcbenchjs.Agent\n\n')
  jar(dir,join(build,'mcbench-plugins.jar'),manifest)
  recordBuild('mcbench-plugins.jar',{role:'startup-agent'})
  console.log('mcbench-plugins.jar  project scripts')
}
export function buildHost(opts={}){
  const home=minecraftHome(opts)
  const {compile,forge}=libraries(home,opts.forge)
  mkdirSync(build,{recursive:true})
  const tmp=mkdtempDisposableSync(join(tmpdir(),'mcbench-build-'))
  try {
    const dir=join(tmp.path,'classes')
    compileJava([...sources(join(host,'src')),...sources(join(host,'bridge'))],compile,dir)
    cpSync(resources,dir,{recursive:true})
    const toml=join(dir,'META-INF/mods.toml')
    writeFileSync(toml,readFileSync(toml,'utf8').replace('${benchVersion}',pkg.version))
    const manifest=join(host,'MANIFEST.MF')
    jar(dir,join(build,'mcbench.jar'),existsSync(manifest)?manifest:null)
    recordBuild('mcbench.jar',{id:'mcbench',minecraft:'1.20.1',loader:'forge',loaderRange:'[47,48)',compiledAgainst:forge})
    console.log('mcbench.jar  Forge '+forge)
    buildPlugins(home,tmp.path)
    if(opts.virtual)buildInput(home,tmp.path)
    const selected=new Set(opts.extension||[])
    if(selected.size){
      const files=compileInputs(resolve(opts.pack||process.env.MC_PACK||'.'),selected)
      for(const mod of selected)buildExtension(mod,files,dir,compile,tmp.path)
    }
  }finally{tmp.remove()}
}
if(import.meta.main)await cli('build-host',args=>{
  const {values:o,positionals}=parse(args,['pack','mc-home','forge','extension'],['virtual'],['extension'])
  if(o.help){console.log('node scripts/host.mjs --mc-home DIR [--forge 47.4.20] [--virtual] [--pack DIR --extension NAME ...]\n可用扩展  '+Object.keys(extensions).join(' '));return}
  if(positionals.length)fail('usage','不接受位置参数')
  buildHost(o)
})
