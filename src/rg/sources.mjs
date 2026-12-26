import { spawnSync } from 'node:child_process'
import { lstatSync, readFileSync, readSync } from 'node:fs'
import { posix, resolve, sep } from 'node:path'
import { isUtf8 } from 'node:buffer'
import { recipePath } from './recipes.mjs'
import { archive, MiB } from './archive.mjs'

const maxArchiveDepth=4
const zip=/\.(?:jar|zip|mrpack)$/i
// New mods can ship text under any extension. Avoid inflating known binary
// assets on a plain query. Inspect all other content for actual UTF-8 text.
const binary=/\.(?:png|jpe?g|gif|bmp|ico|webp|dds|tga|ogg|wav|mp3|flac|mp4|webm|ttf|otf|woff2?|blend\d*|psd|glb|pdf|so|dll|dylib|exe|ser|nbt|dat|mca|mcr|mcstructure|gz|xz|zst|7z|rar|jar\.disabled|bin|rsa|dsa|der|p12|jks|keystore)$/i
const skips=['saves','backups','logs','crash-reports','screenshots','libraries','librariesCache','node_modules','.git']
const hide=new Set(['launcher_accounts.json','usercache.json','usernamecache.json','servers.dat','servers.dat_old','accounts.json','authlib-injector.log'])
const json=/\.(?:jsonl?|ndjson|mcmeta)$/i
const patterns={
  data:/(?:^|\/)data\/[^/]+\//,
  asset:/(?:^|\/)assets\/[^/]+\//,
  model:/(?:^|\/)assets\/[^/]+\/models\/.+\.json$/,
  blockstate:/(?:^|\/)assets\/[^/]+\/blockstates\/.+\.json$/,
  texture:/(?:^|\/)assets\/[^/]+\/textures\/.+\.png(?:\.mcmeta)?$/,
  recipe:recipePath,
  tag:/(?:^|\/)data\/[^/]+\/tags\/.+\.json$/i,
  loot:/(?:^|\/)data\/[^/]+\/loot_tables?\/.+\.json$/i,
  advancement:/(?:^|\/)data\/[^/]+\/advancements?\/.+\.json$/i,
  worldgen:/(?:^|\/)data\/[^/]+\/worldgen\/.+\.json$/i,
  lang:/(?:^|\/)lang\/[^/]+\.(?:json|lang|snbt)$/i,
  quest:/(?:^|\/)(?:ftbquests|quests?|betterquesting)\/.*\.(?:json|snbt|lang|js|zs|txt)$/i,
  config:/(?:^|\/)(?:defaultconfigs|config|serverconfig)\/|[.](?:toml|properties|cfg|ini|conf|yml|yaml)$/i,
  script:/(?<!\.d)\.(?:[cm]?[jt]s|zs|mcfunction|lua|groovy|kts|py|zsh|sh)$/i,
  docs:/\.(?:mdx?|adoc|rst|txt)$/i,
  mixin:/(?:mixin[^/]*|refmap)\.json$/i,
  manifest:/(?:^|\/)(?:META-INF\/(?:neoforge\.mods\.toml|mods\.toml|manifest\.mf|jarjar\/metadata\.json)|fabric\.mod\.json|quilt\.mod\.json|mcmod\.info|pack\.mcmeta|manifest\.json|modrinth\.index\.json)$/i,
  class:/\.class$/,types:/\.d\.[cm]?ts$/,zs:/\.zs$/,snbt:/\.snbt$/,mcfunction:/\.mcfunction$/,
  js:/\.[cm]?jsx?$/,ts:/\.[cm]?tsx?$/,json:/\.json$/,toml:/\.toml$/,java:/\.java$/,log:/\.log(?:\.\d+)?$/
}
export const typeList=Object.keys(patterns).sort().join(' ')

// Accept full file IDs for arbitrary data and resource packs. Only strip
// known asset prefixes. A model named item/x is not necessarily the item x.
function resourceId(path,requested) {
  const recipe=path.match(recipePath)
  if(recipe){
    const [,ns,domain,name]=recipe
    const id=ns+':'+name,fileId=ns+':'+domain+'/'+name+'.json'
    if(!requested||requested===id||requested===fileId)return {root:'data',id:requested??id,domain,fileId}
    return
  }
  const m=path.match(/^(?:.*\/)?(data|assets)\/([^/]+)\/(.+)$/)
  if(!m)return
  const [,root,ns,local]=m
  const fileId=ns+':'+local
  if(fileId===requested)return {root,id:fileId,domain:local.includes('/')?local.split('/',1)[0]:'',fileId}
  if(root==='assets'){
    const a=local.match(/^(?:(textures)\/(.+)\.png|(models|blockstates|items)\/(.+)\.json)$/)
    if(!a)return
    const id=ns+':'+(a[2]??a[4])
    if(!requested || id===requested)return {root,id,domain:a[1]??a[3],fileId}
    return
  }
  const special=local.match(/^(functions?|structures?)\/(.+)\.(mcfunction|nbt)$/)
  if(special && (!requested || requested===ns+':'+special[2]))return {root,id:ns+':'+special[2],domain:special[1],fileId}
  if(!local.endsWith('.json'))return
  const parts=local.slice(0,-5).split('/')
  const tag=parts[0]==='tags'
  if(requested?.startsWith('#') && !tag)return
  const type=tag?1:0
  const n=type+(parts[type]==='worldgen'?2:1)
  if(parts.length<=n)return
  const id=ns+':'+parts.slice(n).join('/')
  if(!requested || requested.replace(/^#/,'')===id)return {root,id:!requested&&tag?'#'+id:id,domain:parts.slice(0,n).join('/'),fileId}
}

export function rg(args,input,maxBuffer=64*MiB) {
  const p=spawnSync('rg',['--no-config',...args],{input,maxBuffer,windowsHide:true,timeout:15000})
  if(p.error?.code==='ENOENT') throw Error('需要将 ripgrep (rg) 放入 PATH')
  if(p.error) throw p.error
  if(p.status!==0 && p.status!==1) throw Error(p.stderr.toString().trim()||'rg failed ('+p.status+')')
  return p.stdout
}
function globber(spec,filesOnly=false,fold=false) {
  if(fold)spec=spec.toLowerCase()
  const negative=spec.startsWith('!'),pattern=negative?spec.slice(1):spec
  if(!pattern || pattern.includes('\0')) throw Error('无效的 -g 路径模式')
  const rooted=pattern.startsWith('/'),path=rooted?pattern.slice(1):pattern
  const exact=/^\*\.[\w.-]+$/.test(path)?s=>s.endsWith(path.slice(1))
    : !/[*?[\]{}]/.test(path)?s=>s===path:s=>posix.matchesGlob(s,path)
  const match=fold?s=>exact(s.toLowerCase()):exact
  const test=rooted?d=>match(d.rel):!path.includes('/')?d=>match(d.name):
    d=>match(d.rel) || (d.inner!==d.rel && match(d.inner))
  const container=zip.test(path)
  return {negative,container,test:container && (negative||!filesOnly)?d=>test(d)||d.containers.some(test):test}
}
function selector(o) {
  const globs=o.globs.map(({spec,fold})=>globber(spec,o.files&&!o.type,fold))
  const accept=!globs.some(g=>!g.negative)
  const forceText=globs.some(g=>!g.negative&&!g.container)
  let rgTypes
  function type(name) {
    if (Object.hasOwn(patterns,name)) return d=>patterns[name].test(d.logical)
    rgTypes??=new Map(rg(['--type-list']).toString().trim().split('\n').map(line=>line.split(': ')))
    const body=rgTypes.get(name)
    if (!body) throw Error('未知类型 '+name+'，用 --type-list 或 -g 选择路径')
    const rules=body.split(', ').map(pattern=>globber(pattern))
    return d=>rules.some(g=>g.test(d))
  }
  const yes=(o.type||[]).map(type),no=(o['type-not']||[]).map(type)
  const allowClasses=o.type?.includes('class') || o.globs.some(({spec})=>!spec.startsWith('!') && spec.toLowerCase().endsWith('.class'))
  return d=>{
    if(o.maxSize!==undefined && d.size>o.maxSize)return false
    if(o.id || o.ids || o['group-by']==='namespace'){
      d.resource=resourceId(d.logical,o.id)
      if(!d.resource && (o.id||o.ids))return false
    }
    if(o.recipe && !patterns.recipe.test(d.logical)) return false
    if((o.field||o.ref) && !json.test(d.name) && !d.explicit) return false
    if(!o.files && !d.explicit){
      if (d.name.endsWith('.class') && !allowClasses) return false
      if (binary.test(d.name) && !forceText) return false
    }
    if(yes.length && !yes.some(f=>f(d)) || no.some(f=>f(d))) return false
    let selected=accept
    for(const g of globs) if(g.test(d)) selected=!g.negative
    return selected
  }
}

const unix=s=>s.split(sep).join('/')
function stdin() {
  const chunks=[]
  let size=0
  for(;;) {
    const part=Buffer.allocUnsafe(65536)
    const count=readSync(0,part,0,part.length,null)
    if(!count)return Buffer.concat(chunks,size)
    size+=count
    if(size>32*MiB)throw Error('标准输入超过 32 MiB')
    chunks.push(part.subarray(0,count))
  }
}
export function* sources(o,paths,state) {
  const selected=selector(o),scope=resolve(o.pack||'.')
  const root=unix(scope+sep)
  let budget=1024*MiB,entries=0
  function take(size,path) {
    if(size>32*MiB){state.warn(path+' 超过 32 MiB');return false}
    if(size>budget) throw Error('本次读取超过 1 GiB，请用 -g、-t 或路径缩小范围')
    budget-=size
    state.bytes+=size
    return true
  }
  function* visit(path,rel,inner,size,read,explicit,depth,targets,containers=[]) {
    if(++entries>2000000) throw Error('文件条目过多，请缩小范围')
    if(depth && !explicit && !targets.length && inner.split('/').length>o.maxDepth)return
    const name=posix.basename(inner)
    if(/[\x00-\x1f\x7f]/.test(path)){state.warn('文件名中含控制字符 '+JSON.stringify(path));return}
    const absolute=depth?null:unix(resolve(scope,path))
    const logical=depth?inner:absolute.startsWith(root)?absolute.slice(root.length):absolute
    const d={path,rel,inner,logical,name,size,explicit,archive:depth>0,containers}
    const container=zip.test(name)
    if(o.cat && container && !targets.length)throw Error('--cat 需要压缩包内的文件路径，请用 --files 列出')
    if(!targets.length && selected(d)) {
      if(o.files) yield d
      else if(!container && take(size,path)){
        let data
        try{data=read()}catch(err){state.warn(path+' '+err.message);return}
        if(!name.endsWith('.class') && (data.includes(0)||!isUtf8(data))) {
          state.binary++
          if(explicit||o.recipe||o.ref||o.field) state.warn(path+' 不是 UTF-8 文本')
          return
        }
        if(data.length!==size) {state.warn(path+' 读取时大小发生变化');return}
        state.documents++
        yield {...d,data}
      }
    }
    if(!container) {
      if(targets.length) state.warn(path+' 不是可打开的压缩包')
      return
    }
    if(depth && !targets.length && (!o.nested || depth>=maxArchiveDepth)) {
      state.nested++
      if(o.nested)state.warn(path+' 超过 '+maxArchiveDepth+' 层自动嵌套限制')
      return
    }
    const warn=m=>state.warn(path+' '+m)
    const parents=[...containers,d]
    let found=false
    let it
    try{
      if(depth && !take(size,path)) return
      it=archive(depth?read():resolve(scope,path),warn)
      state.archives++
    }catch(e){warn(e.message);return}
    try {
      for(;;) {
        let next
        try {next=it.next()}catch(e){warn(e.message);return}
        if(next.done) break
        const member=next.value
        if(targets.length && targets[0]!==member.name) continue
        found=true
        const suffix='!/'+member.name
        yield* visit(path+suffix,rel+suffix,member.name,member.size,member.read,targets.length===1,depth+1,
          targets.length?targets.slice(1):targets,parents)
      }
    } finally {it.return()}
    if(targets.length && !found) warn('找不到 '+targets[0])
  }
  for(const raw of paths) {
    if(raw==='-'){
      const data=stdin()
      yield* visit('<stdin>','<stdin>','<stdin>',data.length,()=>data,true,0,[])
      continue
    }
    const [first,...targets]=unix(raw).split('!/')
    if(targets.length>maxArchiveDepth || targets.some(s=>!s)) throw Error('层级过深或成员路径为空 '+raw)
    const location=resolve(scope,first)
    let info
    try{info=lstatSync(location)}catch(e){state.warn(e.message);continue}
    if(info.isFile()) {
      yield* visit(first,first,first,info.size,()=>readFileSync(location),true,0,targets)
    } else if(info.isDirectory() && !targets.length && !o.cat) {
      // An explicitly selected instance may itself live beneath an ignored build or cache directory.
      const flags=['--files','-0','--sort','path','--no-ignore-parent']
      if(Number.isFinite(o.maxDepth))flags.push('--max-depth',String(o.maxDepth))
      if(o.hidden)flags.push('--hidden')
      if(o['no-ignore'])flags.push('--no-ignore')
      for(const k of skips)flags.push('-g','!**/'+k+'/**')
      const p=spawnSync('rg',['--no-config',...flags],{cwd:location,maxBuffer:64*MiB,windowsHide:true,timeout:30000})
      if(p.error)throw p.error
      if(p.status!==0 && p.status!==1)state.warn(p.stderr.toString().trim()||'目录读取失败 '+first)
      for(const file of p.stdout.toString().split('\0')) {
        const rel=unix(file)
        if(!rel || hide.has(posix.basename(rel))) continue
        const path=posix.join(first,rel),full=resolve(location,file)
        let stat
        try{stat=lstatSync(full)}catch(e){state.warn(e.message);continue}
        if(!stat.isFile())continue
        yield* visit(path,rel,rel,stat.size,()=>readFileSync(full),false,0,[])
      }
    } else state.warn(raw+' 需要普通文件、压缩包成员或目录')
  }
}
