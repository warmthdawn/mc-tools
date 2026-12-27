// The game starts this executable with private pipes. Nothing from a socket is
// ever interpreted as a module name, Java member, path, or script.
import { createHash } from 'node:crypto'
import { constants, lstatSync, openSync, readFileSync, closeSync, readdirSync, fstatSync } from 'node:fs'
import { dirname, isAbsolute, join } from 'node:path'
import { pathToFileURL } from 'node:url'
import { createInterface } from 'node:readline'
import { Console } from 'node:console'

const word = /^[a-z][a-z0-9_.-]{0,63}$/
const reader = /^[a-z][a-z0-9_.-]*:[a-z][a-z0-9_./-]*$/
const object = x => !!x && typeof x === 'object' && !Array.isArray(x)
const exact = v => typeof v==='string' && /^[A-Za-z0-9_+.-]{1,128}$/.test(v)
const versions = v => Array.isArray(v) ? v.length > 0 && v.every(exact) : exact(v)
const matches = (want, actual) => [].concat(want).includes(actual)
function check(ok, message) { if(!ok) throw new Error(message) }
function keys(o, names) {
  check(object(o) && Object.keys(o).every(k=>names.includes(k)), 'Expected only '+names.join(', '))
}

// A literal header can be checked without evaluating imports or top-level code.
export function metadata(source) {
  const header=source.split('\n',1)[0].trim()
  check(header.startsWith('// mcbench '),'Missing // mcbench JSON header')
  const m=JSON.parse(header.slice(11))
  keys(m,['api','id','side','targets'])
  check(typeof m.id==='string' && word.test(m.id) && Number.isInteger(m.api),'Invalid plugin id or API')
  check(['both','client','server'].includes(m.side),'Expected side client, server or both')
  check(Array.isArray(m.targets) && m.targets.length>0,'Missing plugin targets')
  for(const t of m.targets){
    keys(t,['minecraft','loader','loaderVersion','mods'])
    check(exact(t.minecraft) && exact(t.loader) && (t.loaderVersion===undefined || versions(t.loaderVersion)),
      'Expected exact Minecraft and loader identifiers')
    check(object(t.mods) && Object.entries(t.mods).every(([id,v])=>word.test(id)&&versions(v)),
      'Declare mods with exact versions, or {} for no mod dependencies')
  }
  return m
}

export function mismatch(m, env) {
  if(m.api!==1)return {reason:'api',expected:m.api,actual:1}
  if(m.side!=='both' && m.side!==env.side)return {reason:'side',expected:m.side,actual:env.side}
  const group=m.targets.filter(t=>t.minecraft===env.minecraft && t.loader===env.loader)
  if(!group.length)return {reason:'platform',expected:m.targets.map(t=>[t.minecraft,t.loader]),actual:[env.minecraft,env.loader]}
  const failures=[]
  for(const t of group){
    const issues=[]
    if(t.loaderVersion && !matches(t.loaderVersion,env.loaderVersion))
      issues.push({id:env.loader,expected:t.loaderVersion,actual:env.loaderVersion??null})
    for(const [id,want] of Object.entries(t.mods)){
      const actual=Object.hasOwn(env.mods,id)?env.mods[id]:null
      if(!matches(want,actual))issues.push({id,expected:want,actual})
    }
    if(!issues.length)return null
    failures.push(issues)
  }
  return {reason:'dependencies',alternatives:failures}
}

function list(directory) {
  check(isAbsolute(directory) && dirname(directory)!==directory,'Expected absolute plugin directory')
  for(const p of [dirname(directory),directory]){
    const stat=lstatSync(p,{throwIfNoEntry:false})
    if(!stat)return []
    check(stat.isDirectory()&&!stat.isSymbolicLink(),'Linked or invalid plugins directory')
  }
  return readdirSync(directory).filter(f=>!f.startsWith('.')&&/\.(?:mjs|mts)$/.test(f)).sort()
}
function moduleText(path) {
  const stat=lstatSync(path)
  check(stat.isFile()&&!stat.isSymbolicLink(),'Expected a regular file')
  const fd=openSync(path,constants.O_RDONLY|constants.O_NOFOLLOW)
  try{
    const current=fstatSync(fd)
    check(current.isFile()&&current.size<=256*1024,'Expected a regular plugin file up to 256 KiB')
    return new TextDecoder('utf-8',{fatal:true}).decode(readFileSync(fd))
  }finally{closeSync(fd)}
}
export async function load(directory,env,startup=false,trackStartup=false){
  const files=list(directory)
  const early=f=>/\.startup\.(?:mts|mjs)$/.test(f)
  const phase=files.filter(f=>early(f)===startup)
  check(phase.length<=32,'Too many plugin files (32 per phase)')
  const callbacks=new Map(), declarations=[], skipped=[], enabled=[], ids=new Set()
  const hash=createHash('sha256')
  let startupError
  if(!startup&&trackStartup){
    const entries=files.filter(early)
    // An unreadable startup script calls for a restart after repair. It should
    // never prevent a separate, valid set of live readers from loading.
    if(entries.length>32)startupError={file:'startup',message:'Too many startup files'}
    else for(const file of entries){
      try{hash.update(JSON.stringify([file,moduleText(join(directory,file))]))}
      catch(e){startupError={file,message:String(e).slice(0,1024)};break}
    }
  }
  for(const file of phase){
    try{
      const path=join(directory,file)
      const source=moduleText(path)
      if(startup)hash.update(JSON.stringify([file,source]))
      const m=metadata(source)
      const why=mismatch(m,env)
      if(why){skipped.push({file,id:m.id,...why});continue}
      check(!ids.has(m.id),'Duplicate plugin '+m.id)
      ids.add(m.id)
      const api={client:env.side==='client',minecraft:env.minecraft,loader:env.loader,loaderVersion:env.loaderVersion,
        mods:Object.freeze({...env.mods})}
      let registering=true
      for(const kind of startup?['transform']:['screen','block','recipe','hud','query','play']){
        api[kind]=(id,options,fn)=>{
          check(registering,'Registration is closed')
          if(startup){
            keys(options,['methods'])
            check(Array.isArray(options.methods) && options.methods.length>0 && options.methods.length<=16 &&
              options.methods.every(n=>typeof n==='string' && n.length<512),'Declare methods to inspect')
            check(typeof fn==='function' && typeof id==='string' && id.length<=512 &&
              /^(?:[A-Za-z_$][\w$]*\.)+[A-Za-z_$][\w$]*$/.test(id),'Expected a target class and transformer')
          }else{
            check(typeof id==='string' && reader.test(id) && id.length<=96,'Invalid reader ID '+id)
            keys(options,['type','select','sided','description','recipeId','whenMissing'])
            check(object(options.select),'Missing select for '+id)
            check(kind!=='recipe'||typeof options.type==='string','Missing recipe type')
            check(!['play','query'].includes(kind)||typeof options.description==='string' &&
              options.description.trim() && options.description.length<=256,'Expected a description for '+id)
            check(fn===undefined || typeof fn==='function','Expected a function for '+id)
            check(options.sided===undefined || kind==='block' && typeof options.sided==='boolean','Invalid sided')
            check(options.recipeId===undefined || kind==='recipe' && typeof options.recipeId==='string','Invalid recipeId')
            check(options.whenMissing===undefined || typeof options.whenMissing==='string','Invalid whenMissing')
            if(['hud','screen','play'].includes(kind) && !api.client){
              skipped.push({file,id,reason:'client_only'});return
            }
          }
          const key=kind+' '+id
          check(!declarations.some(d=>d.key===key),'Duplicate registration '+key)
          check(declarations.length<(startup?16:160),'Too many registrations')
          if(fn)callbacks.set(key,fn)
          declarations.push({file,key,id,kind,...options,callback:!!fn})
        }
      }
      const entry=await import(pathToFileURL(path).href)
      check(typeof entry.default==='function','Expected a default registration function')
      try{await entry.default(Object.freeze(api))}finally{registering=false}
      enabled.push({file,...m})
    }catch(e){
      const error=e instanceof Error?e:Error(String(e))
      error.file=file
      throw error
    }
  }
  return {description:{enabled,skipped,declarations,fingerprint:hash.digest('hex'),
    ...(startupError?{startupError}:{})},callbacks}
}

function fault(e){
  const location=String(e?.stack??'').split('\n').find(s=>s.includes('.mjs:')||s.includes('.mts:'))
  const line=location?.match(/:(\d+):\d+\)?$/)
  return {file:e?.file??'runtime',message:String(e).slice(0,1024),...(line && !location.includes(import.meta.url)?{line:+line[1]}:{})}
}
async function main(){
  // stdout carries only framed protocol data. Normal console output goes to the game log.
  globalThis.console=new Console(process.stderr,process.stderr)
  let state
  const input=createInterface({input:process.stdin,crlfDelay:Infinity})
  for await(const line of input){
    let payload
    try{
      check(Buffer.byteLength(line)<=4*1024*1024,'Plugin request too large')
      const request=JSON.parse(line)
      if(!state){
        state=await load(request.directory,request.env,request.startup,request.trackStartup)
        payload=state.description
      }else{
        const fn=state.callbacks.get(request.key)
        check(fn,'Unknown plugin callback')
        payload=await fn(request.snapshot,request.args??{})
      }
      const json=JSON.stringify({value:payload??null},(_,v)=>{
        if(typeof v==='number'&&!Number.isFinite(v))throw Error('Invalid non-finite value')
        return v
      })
      check(Buffer.byteLength(json)<=1024*1024,'Plugin response too large')
      process.stdout.write(json+'\n')
    }catch(e){process.stdout.write(JSON.stringify({error:fault(e)})+'\n')}
  }
  process.exit(0)
}
if(import.meta.main)await main()
