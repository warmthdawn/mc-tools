import { createHash } from 'node:crypto'
import { join, resolve, dirname, delimiter, basename } from 'node:path'
import { existsSync, mkdirSync, readFileSync, readdirSync, mkdtempSync, renameSync, rmSync, statSync, copyFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { spawnSync } from 'node:child_process'
import { fail } from '../common/cli.mjs'
import { pythonExecutable } from '../common/python.mjs'
import { archive } from '../rg/archive.mjs'

export const root = resolve(import.meta.dirname,'../..')
export const build = join(root,'build')
export const cache = resolve(process.env.MCTOOLS_CACHE || join(process.env.XDG_CACHE_HOME||join(homedir(),'.cache'),'mc-tools'))
export const version='1.20.1-20230612.114412'

export function minecraftHome(opts={}) {
  if(opts['mc-home']||process.env.MC_HOME) return resolve(opts['mc-home']||process.env.MC_HOME)
  const pack=resolve(opts.pack||process.env.MC_PACK||'.')
  if(basename(dirname(pack))==='versions')return dirname(dirname(pack))
  if(existsSync(join(pack,'.mcenv.json'))){
    const ref=JSON.parse(readFileSync(join(pack,'.mcenv.json'),'utf8'))
    if(ref.root) return resolve(ref.root)
  }
  return pack
}

export function execute(exe, args, opts={}) {
  const run=spawnSync(exe,args,{encoding:'utf8',timeout:120000,maxBuffer:64<<20, ...opts})
  if(run.error?.code==='ENOENT')fail('executable_missing','找不到 '+exe+'，请设置 JAVA_HOME 或 PATH')
  if(run.error) throw run.error
  if(run.status!==0)fail('process_failed',(run.stderr || run.stdout || String(run.signal)).trim(),{exitCode:run.status,signal:run.signal,...(run.stderr&&run.stdout?{stdout:run.stdout}:{})})
  return run.stdout
}
export function jdk(name='java') {
  const base=process.env.JAVA_HOME
  return base?join(base,'bin',name):name
}
export const artifacts={
  asm:['org.ow2.asm','asm','9.7.1','8cadd43ac5eb6d09de05faecca38b917a040bb9139c7edeb4cc81c740b713281'],
  commons:['org.ow2.asm','asm-commons','9.7.1','9a579b54d292ad9be171d4313fd4739c635592c2b5ac3a459bbd1049cddec6a0'],
  tree:['org.ow2.asm','asm-tree','9.7.1','9929881f59eb6b840e86d54570c77b59ce721d104e6dfd7a40978991c2d3b41f'],
  analysis:['org.ow2.asm','asm-analysis','9.7.1','85b29371884ba31bb76edf22323c2c24e172c3267a67152eba3d1ccc2e041ef2'],
  util:['org.ow2.asm','asm-util','9.7.1','f885be71b5c90556f5f1ad1c4f9276b29b96057c497d46666fe4ddbec3cb43c6'],
  gson:['com.google.code.gson','gson','2.10.1','4241c14a7727c34feea6507ec801318a3d4a90f070e4525681079fb94ee4c593'],
  srg:['net.minecraftforge','srgutils','0.5.6','1aaf0178677961242c52e101c1ba8e1ee96dad054295e20eb15b98f4e6fe2e3d'],
  vineflower:['org.vineflower','vineflower','1.10.1','b9b208e50793b64657a6b6292067526613f549de7405f9243624b02f4276e409']
}
function hash(paths){
  const h=createHash('sha256')
  for(const p of paths) h.update(readFileSync(p))
  return h.digest('hex')
}
export function dependency(key,home,prepare=false,download=false) {
  if(key==='vineflower' && process.env.VINEFLOWER_JAR && !prepare) return resolve(process.env.VINEFLOWER_JAR)
  const [group,name,v,expected]=artifacts[key], file=name+'-'+v+'.jar'
  const rel=group.replaceAll('.','/')+'/'+name+'/'+v+'/'+file
  const url=(key==='srg'?'https://maven.minecraftforge.net/':'https://repo.maven.apache.org/maven2/')+rel
  const gradle=join(process.env.GRADLE_USER_HOME||join(homedir(),'.gradle'),'caches/modules-2/files-2.1',group,name,v)
  const dest=join(build,'deps',file)
  const paths=[dest, join(home,'libraries',rel), join(homedir(),'.m2/repository',rel)]
  if(existsSync(gradle)) for(const part of readdirSync(gradle))paths.push(join(gradle,part,file))
  const src=paths.find(p=>existsSync(p)&&hash([p])===expected)
  if(src && (!prepare||src===dest))return src
  if(!src&&!download)fail('dependency_missing','缺少 '+file+'，设置 MC_HOME 或运行 node scripts/deps.mjs --fetch')
  mkdirSync(dirname(dest),{recursive:true})
  const tmp=mkdtempSync(join(dirname(dest),'.prepare-')), part=join(tmp,file)
  try{
    if(src)copyFileSync(src,part)
    else execute('curl',['--disable','--fail','--silent','--show-error','--proto','=https','--max-time','90','--max-filesize','16777216','-o',part,url])
    if(hash([part])!==expected)fail('digest_mismatch',file+' 的 SHA-256 不匹配')
    renameSync(part,dest)
  } finally {rmSync(tmp,{recursive:true,force:true})}
  return dest
}

export function compiler(home, sources, libs) {
  const java=sources.map(n=>join(root,'src/java',n+'.java'))
  const deps=libs.map(n=>dependency(n,home))
  const tag=hash([...java,...deps]).slice(0,24)
  const base=join(cache,'java'), dir=join(base,tag)
  if(!existsSync(dir)) {
    mkdirSync(base,{recursive:true,mode:0o700})
    const temp=mkdtempSync(join(base,'.javac-'))
    try {
      execute(jdk('javac'),['-encoding','UTF-8','--release','17','-proc:none','-cp',deps.join(delimiter),'-d',temp,...java])
      try {renameSync(temp,dir)}catch(e){if(!existsSync(dir))throw e}
    }finally{rmSync(temp,{recursive:true,force:true})}
  }
  return (name,args,opts)=>execute(jdk(),['-Xmx768m','-cp',[dir,...deps].join(delimiter),name,...args],opts)
}

// Use the same instance evidence as mcenv before loading versioned classes.
export function gameTarget(pack){
  const proc=spawnSync(pythonExecutable(),['-EBs',join(root,'src/mcenv.py'),'inspect','-C',pack],
    {encoding:'utf8',timeout:30000})
  if(proc.error)fail('target_unavailable','无法调用 mcenv 检查目标版本',{pack,cause:proc.error.code})
  let result
  try{result=JSON.parse(proc.stdout)}catch{fail('target_unavailable','无法读取 mcenv inspect 结果',{pack})}
  if(!result.ok)fail(result.error?.code??'target_unavailable','无法确认整合包目标版本',result.error)
  const {mc,loader,loaderVersion}=result.target
  if(mc==='1.21.1' && loader==='neoforge')
    return {mc,loader,loaderVersion,verified:true}
  const expected={mc:version.split('-')[0],loader:'forge'}
  if((mc&&mc!==expected.mc)||(loader&&loader!==expected.loader))
    fail('game_target_mismatch','自动游戏类支持 Forge 1.20.1 和 NeoForge 1.21.1，请指定匹配的 JAR 或映射',
      {pack:result.directory,expected,actual:{mc,loader}})
  return {...expected,verified:!!(mc&&loader)}
}

export function gameJar(home) {
  return join(home,'libraries/net/minecraft/client',version,'client-'+version+'-srg.jar')
}

function neoManifest(path,v) {
  for(const entry of archive(path,()=>{})){
    if(entry.name!=='META-INF/MANIFEST.MF'||entry.size>1024*1024)continue
    const sections=entry.read().toString().replaceAll('\r','').replaceAll('\n ','').split('\n\n')
    const versionOf=title=>sections.find(s=>s.split('\n').includes('Specification-Title: '+title))
      ?.match(/^Implementation-Version: (.+)$/m)?.[1]
    const form=versionOf('Minecraft')
    if(versionOf('NeoForge')===v && /^1\.21\.1-[\w.-]+$/.test(form))return form
  }
}

export function gameLibraries(home,target) {
  if(target?.loader!=='neoforge')return {jars:[gameJar(home)]}
  const v=target.loaderVersion
  if(!/^21\.1\.\d+(?:-[\w.-]+)?$/.test(v))fail('game_jar_missing','需要明确的 NeoForge 21.1.x 版本，请指定匹配的 JAR')
  const name='neoforge-'+v, lib=join(home,'libraries/net/neoforged/neoforge',v)
  const universal=join(lib,name+'-universal.jar'), dev=join(build,'neo-dev/moddev/artifacts',name+'.jar')
  const form=existsSync(universal)&&neoManifest(universal,v)
  const candidates=[universal]
  if(form){
    for(const side of ['client','server']){
      // The installer writes only changed classes to the patch JAR. Resolve the
      // underlying named archive from the same build's NeoForm metadata.
      const patch=join(lib,name+'-'+side+'.jar')
      const base=join(home,'libraries/net/minecraft',side,form,side+'-'+form+'-srg.jar')
      candidates.push(patch,base)
      if(!existsSync(patch)||!existsSync(base))continue
      const names=[]
      for(const {name} of archive(patch,()=>{}))if(name.endsWith('.class'))names.push(name)
      if(names.length)return {jars:[patch,base,universal],shadowed:{[base]:names}}
    }
  }
  if(existsSync(dev)&&neoManifest(dev,v))return {jars:[dev]}
  fail('game_jar_missing','找不到完整的 NeoForge 游戏库，请核对加载器版本或指定 JAR',{target,candidates:[...candidates,dev]})
}

function clientMappings(home) {
  const dir=join(home,'libraries/net/minecraft/client')
  const versions=existsSync(dir)?readdirSync(dir).filter(v=>/^1\.21\.1(?:-[\w.-]+)?$/.test(v)).sort():[]
  return versions.map(v=>join(dir,v,'client-'+v+'-mappings.txt'))
}
export function mappings(opts,home,target) {
  let manual=opts.mappings || process.env.MC_MAPPINGS
  if(manual){
    manual=resolve(manual)
    return statSync(manual).isDirectory()?join(manual,'members.tsv'):manual
  }
  const neo=target?.loader==='neoforge'
  const named=neo?[
    ...clientMappings(home),
    join(process.env.GRADLE_USER_HOME||join(homedir(),'.gradle'),'caches/neoformruntime/artifacts/minecraft_1.21.1_client_mappings.txt')
  ].find(f=>existsSync(f)&&hash([f])==='140c47931cccc8fc9e4c22d7603e2d714d1a953a146f51ea7397d95c955536ec'):
    join(dirname(gameJar(home)),'client-'+version+'-mappings.txt')
  const srg=neo?null:join(home,'libraries/de/oceanlabs/mcp/mcp_config',version,'mcp_config-'+version+'-mappings-merged.txt')
  if(!named || !existsSync(named) || srg&&!existsSync(srg))
    fail('mappings_missing','请提供 '+(neo?'NeoForge 1.21.1 的本地官方映射':'Forge 1.20.1 的 MC_HOME')+' 或 --mappings members.tsv')
  const dir=join(cache,'mappings'), dest=join(dir,(neo?'1.21.1':version)+'-'+hash([named,srg,join(root,'src/java/BuildNames.java')].filter(Boolean)).slice(0,16)+'.tsv')
  if(!existsSync(dest)){
    mkdirSync(dir,{recursive:true,mode:0o700})
    const tmp=mkdtempSync(join(dir,'.mapping-')), part=join(tmp,'members.tsv')
    try {
      compiler(home,['BuildNames'],['srg'])('BuildNames',[named,srg??'-',part])
      renameSync(part,dest)
    }finally{rmSync(tmp,{recursive:true,force:true})}
  }
  return dest
}
