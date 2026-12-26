import { join, resolve, delimiter, dirname } from 'node:path'
import { existsSync, mkdirSync, mkdtempDisposableSync, readFileSync, readdirSync, writeFileSync, cpSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { fail,cli,parse } from '../src/common/cli.mjs'
import { root,build,dependency,gameJar,execute,jdk,minecraftHome } from '../src/java/runtime.mjs'
import { archive } from '../src/rg/archive.mjs'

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

const mods={
  kubejs:[/^kubejs-forge-2001\.6\.5-.*\.jar$/i,'[2001.6.5,2001.7)'],
  crt:[/^crafttweaker-forge-1\.20\.1-14\..*\.jar$/i,'[14,15)'],
  jei:[/^jei-1\.20\.1-forge-.*\.jar$/i,'[15.20.0.130,16)'],
  emi:[/^emi-.*1\.20\.1.*forge.*\.jar$/i,'[1.1,1.2)'],
  create:[/^create-1\.20\.1-6\.0\.8\.jar$/i,'[6.0.8]']
}
function buildExtension(mod,pack,classes,cp,temp){
  const [pattern,range]=mods[mod]??[]
  if(!pattern) fail('usage','未知扩展 '+mod)
  const folder=join(pack,'mods')
  const matches=readdirSync(folder).filter(f=>pattern.test(f))
  if(matches.length!==1) fail('mod_jar_required','需要一份 '+mod+' 模组 JAR，请检查 --pack 目录')
  const file=join(folder,matches[0])
  const deps=[classes,...cp,file]
  if(mod==='kubejs'){
    const rhino=readdirSync(folder).filter(f=>/^rhino-forge-2001\.2\..*\.jar$/i.test(f))
    if(rhino.length!==1)fail('mod_jar_required','需要一份 Rhino 2001.2 JAR')
    deps.push(join(folder,rhino[0]))
  }
  if(mod==='create'){
    for(const e of archive(file,message=>{throw Error(message)})){
      if(!/^META-INF\/jarjar\/(?:Ponder-|Registrate-|flywheel-)[^/]*\.jar$/.test(e.name))continue
      const local=join(temp,'create-'+deps.length+'.jar')
      writeFileSync(local,e.read())
      deps.push(local)
    }
  }
  const dir=join(temp,mod)
  compileJava(sources(join(host,'extensions',mod)),deps,dir)
  const meta=join(dir,'META-INF/mods.toml')
  mkdirSync(dirname(meta))
  const id='mcbench_'+mod
  const toml=['modLoader="javafml"','loaderVersion="[47,48)"','license="All Rights Reserved"',
    '[[mods]]','modId="'+id+'"','version="0.1.0"','displayName="MC Bench '+mod+'"','displayTest="IGNORE_ALL_VERSION"']
  const side=['crt','kubejs','create'].includes(mod)?'BOTH':'CLIENT'
  const modId=mod==='crt'?'crafttweaker':mod
  const requires=[['minecraft','[1.20.1]'],['mcbench','[0.1.0]'],[modId,range]]
  if(mod==='kubejs')requires.push(['rhino','[2001.2.2-build.1,2001.3)'],['architectury','[9.1.12,)'])
  for(const [key,v] of requires){
    toml.push('[[dependencies.'+id+']]','modId="'+key+'"','mandatory=true','versionRange="'+v+'"',
      'ordering="AFTER"','side="'+side+'"')
  }
  writeFileSync(meta,toml.join('\n')+'\n')
  jar(dir,join(build,'mcbench-'+mod+'.jar'))
  console.log('mcbench-'+mod+'.jar  '+matches[0])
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
  console.log('mcbench-input.jar  + mcbench-device.jar')
}
export function buildHost(opts={}){
  const home=minecraftHome(opts)
  const {compile,forge}=libraries(home,opts.forge)
  mkdirSync(build,{recursive:true})
  const tmp=mkdtempDisposableSync(join(tmpdir(),'mcbench-build-'))
  try {
    const dir=join(tmp.path,'classes')
    compileJava(sources(join(host,'src')),compile,dir)
    cpSync(resources,dir,{recursive:true})
    const manifest=join(host,'MANIFEST.MF')
    jar(dir,join(build,'mcbench.jar'),existsSync(manifest)?manifest:null)
    console.log('mcbench.jar  Forge '+forge)
    if(opts.virtual)buildInput(home,tmp.path)
    for(const mod of new Set(opts.extension||[]))buildExtension(mod,resolve(opts.pack||process.env.MC_PACK||'.'),dir,compile,tmp.path)
  }finally{tmp.remove()}
}
if(import.meta.main)await cli('build-host',args=>{
  const {values:o,positionals}=parse(args,['pack','mc-home','forge','extension'],['virtual'],['extension'])
  if(o.help){console.log('node scripts/host.mjs --mc-home DIR [--forge 47.4.20] [--virtual] [--pack DIR --extension jei --extension emi --extension create --extension kubejs --extension crt]');return}
  if(positionals.length)fail('usage','不接受位置参数')
  buildHost(o)
})
