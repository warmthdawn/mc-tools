import { readFileSync, existsSync } from 'node:fs'
import { resolve } from 'node:path'
import { parseArgs } from 'node:util'
import { printVersion } from '../common/cli.mjs'
import { matcher } from './match.mjs'
import { projectAll } from './project.mjs'
import { sources,typeList,rg } from './sources.mjs'
const help=`mcrg  查脚本、配置、资源和归档。当前配方用 mcquery server recipe，Java 符号用 mcjava。

  mcrg [选项] PATTERN [PATH ...]           路径可为目录、文件、JAR、ZIP、包内路径或 -
  mcrg --files [-g GLOB] [-t TYPE] [PATH ...]
  mcrg --id demo:item/gear [PATH ...]  由 ID 查数据或资源文件，#ID 只查标签
  mcrg --ref ID [PATH ...]   精确搜 JSON 键和字符串值，可重复，不限字段
  mcrg --id demo:chests/ruin --ref '*' -t loot   列出战利品表中的完整 ID
  mcrg --cat 'mods/example.jar!/data/example/recipes/gear.json'

  -f FILE 从文件逐行读模式   -U 跨行   --multiline-dotall 让 . 匹配换行\n  -e REGEX 可重复   -F 字面量   -i 忽略大小写   -S 智能大小写   -s 区分大小写
  -w 整词   -x 整行   -v 反选   -o 只显示匹配   -P PCRE2   -n 行号（默认）
  -N 无行号   --column 字节列   -I 无路径   -C/-A/-B N 上下文   -M N 列宽，0 不裁剪
  --iglob GLOB 忽略路径大小写   -G GLOB 排除   -d N 目录深度   --max-filesize 2M\n  -g GLOB 路径筛选，! 排除   -t TYPE 类型   -T TYPE 排除类型   --type-list 类型表
  --files-without-match 未命中文件   --count-matches 逐次计数   --include-zero 包含零\n  -b 字节偏移   --trim 去掉行首空白   --ids 只列资源 ID   --group-by type|namespace|archive 按文件汇总\n  -l 文件名   -0 NUL 分隔文件名   -c 逐文件计数   -m N 每份上限   -q 静默
  --limit N 总命中上限   --json 每行一条 JSON   --stats 统计写入 stderr
  --pack DIR 或 MC_PACK  设置相对路径根目录，默认当前目录
  --nested 进入嵌套 JAR/ZIP   --no-ignore   --hidden
  --field '/results/*/chance'  JSON 字段，可重复，* 一层，** 多层，按值匹配
  -t class 查 .class 的 UTF-8 常量   --files -t class 列类名
  mcrg -C2 -g '*.js' 'minecraft:iron_ingot'
  mcrg --id minecraft:item/iron_ingot -t model --field 'textures/*'
  mcrg -t loot --field '**/condition' random_chance
  离线核对配方文件可用 --input、--output、--recipe-type，仅匹配直接声明。
退出码 0 命中，1 未命中，2 参数错误、读取不完整或有用途待查的引用。详见 docs/mcrg.md`

const resourceId = /^#?[a-z0-9_.-]+:[a-z0-9_./-]+$/
const options={}
function flags(type,table,multiple=false) {
  for(const pair of table.split(/\s+/)){
    const [name,short]=pair.split(':')
    options[name]={type,...(short?{short}:{}),multiple}
  }
}
flags('boolean','help:h fixed-strings:F ignore-case:i case-sensitive:s smart-case:S word-regexp:w line-regexp:x invert-match:v pcre2:P only-matching:o')
flags('boolean','no-heading no-config max-columns-preview multiline:U multiline-dotall glob-case-insensitive')
flags('boolean','count-matches include-zero files-without-match trim byte-offset:b ids')
flags('boolean','files cat files-with-matches:l count:c null:0 quiet:q no-filename:I with-filename:H line-number:n no-line-number:N column json stats')
flags('boolean','hidden no-ignore nested type-list')
flags('string','ref field glob:g glob-not:G iglob file:f type:t type-not:T regexp:e',true)
flags('string','pack limit max-count:m context:C after-context:A before-context:B max-columns:M color')
flags('string','input output recipe-type id max-depth:d max-filesize group-by')

export function parse(args,env=process.env) {
  const {values:o,positionals:paths,tokens}=parseArgs({args,options,allowPositionals:true,tokens:true})
  if(o.help||o['type-list'])return o
  const reject=message=>{throw Error(message)}
  const integer=(key,def,min=0,max=Number.MAX_SAFE_INTEGER)=>{
    if(o[key]===undefined)return def
    const n=Number(o[key])
    if(!/^\d+$/.test(o[key]) || !Number.isSafeInteger(n) || n<min || n>max)reject('无效的 --'+key)
    return n
  }
  for(const [k,v] of Object.entries(o)) if(v==='')reject('--'+k+' 不能为空')
  if(o.field){
    if(o.field.includes(''))reject('--field 不能为空')
    o.field=[...new Set(o.field)]
    if(o.field.length>32)reject('--field 最多 32 个不同字段')
  }
  o.pack??=env.MC_PACK
  const check=(...keys)=>keys.some(k=>o[k]!==undefined)
  o.globs=tokens.filter(t=>t.kind==='option' && ['glob','glob-not','iglob'].includes(t.name))
    .map(t=>({spec:(t.name==='glob-not'?'!':'')+t.value,fold:t.name==='iglob'||o['glob-case-insensitive']}))
  o.maxDepth=integer('max-depth',Infinity)
  if(o['max-filesize']){
    const m=/^(\d+)([KMG]?)$/i.exec(o['max-filesize'])
    if(!m)reject('--max-filesize 需要字节数或 K、M、G 后缀')
    o.maxSize=Number(m[1])*1024**' KMG'.indexOf(m[2].toUpperCase()||' ')
    if(!Number.isSafeInteger(o.maxSize))reject('--max-filesize 超出范围')
  }
  if(o['multiline-dotall'])o.multiline=true
  if(o['group-by'] && !['type','namespace','archive'].includes(o['group-by']))reject('--group-by 需要 type、namespace 或 archive')
  if(o.ids && !check('regexp','file','field','ref','input','output','recipe-type'))o.files=true
  if(o.id) {
    if(!resourceId.test(o.id))reject('请用完整的 namespace:path 或 #namespace:path')
    if(o.cat)reject('--id 可用 -e 搜正文或 --field 查字段，不能和 --cat 合用')
    // Bare ID queries only visit directories. With an explicit projection
    // or pattern, filter filenames first and read only the selected bodies.
    if(!check('regexp','file','field','ref','input','output','recipe-type')&&o['group-by']!=='type')o.files=true
  }
  const unique=(...keys)=>{if(keys.filter(k=>o[k]).length>1)reject('不能组合 '+keys.map(k=>'--'+k).join('、'))}
  unique('files','cat')
  unique('ignore-case','smart-case','case-sensitive')
  unique('count','count-matches','files-with-matches','files-without-match','only-matching','ids','group-by')
  unique('count-matches','invert-match')
  if(o['include-zero'] && !o.count && !o['count-matches'])reject('--include-zero 需要 -c 或 --count-matches')
  if(o.multiline && (o.field||o.ref||o.type?.includes('class')||check('input','output','recipe-type')||o['group-by']==='type'))reject('-U 只匹配原始文本，不跨越 JSON 字段、配方或类常量')
  if(o['byte-offset'] && (o.field||o.ref||o.type?.includes('class')||check('input','output','recipe-type')))reject('-b 需要原始文本')
  unique('no-filename','with-filename')
  unique('line-number','no-line-number')
  unique('invert-match','only-matching')
  if(o.color && o.color!=='never' && o.color!=='auto')reject('当前只支持无颜色输出')
  if(o.null && (!o.files && !o['files-with-matches'] && !o['files-without-match'] && !o.ids || o.json))reject('-0 仅用于路径或 ID 的文本输出')
  if(o.field && (o.files||o.cat))reject('--field 需要 JSON 文件')
  if(o.ref && check('files','cat','field','input','output'))reject('--ref 独立查引用，可用 -t 或 --recipe-type 缩小范围')
  if(check('input','output','recipe-type') || o['group-by']==='type'){
    if(o.files||o.cat||o.field)reject('配方条件与当前模式不兼容')
    o.recipe={}
    if(o.input)o.recipe.input=o.input
    if(o.output)o.recipe.output=o.output
    if(o['recipe-type'])o.recipe.type=o['recipe-type']
  }
  const ids=new Set(o.ref)
  const all=ids.delete('*')
  for(const id of [o.input,o.output])if(id){
    ids.add(id)
    if(id.startsWith('#'))ids.add(id.slice(1))
  }
  if([...ids].some(id=>!resourceId.test(id)) ||
    (o.recipe?.type && (!resourceId.test(o.recipe.type)||o.recipe.type.startsWith('#'))))
    reject('需要完整的 namespace:path 或 #namespace:path，配方类型不能是标签')
  if(o.ref||o.input||o.output)o.acceptRef=all?id=>resourceId.test(id):id=>ids.has(id)
  const lineFlags=check('regexp','file','count-matches','files-without-match','multiline','byte-offset','context','after-context','before-context','fixed-strings','only-matching','column','invert-match','max-count')
  if((o.files||o.cat) && (lineFlags || o.count || o['files-with-matches']))reject('列路径或原文模式不接受行匹配选项')
  if(o.cat && (paths.length!==1 || check('json','glob','iglob','glob-not','type','type-not','quiet','limit','line-number','nested','max-depth','max-filesize','group-by','ids')))reject('--cat 只接受一个确切文本路径')
  o.limit=integer('limit',Infinity,1)
  o.maxCount=integer('max-count',Infinity,1)
  o.maxColumns=integer('max-columns',480)
  const ctx=integer('context',0,0,10000)
  o.before=integer('before-context',ctx,0,10000)
  o.after=integer('after-context',ctx,0,10000)
  if(!o.files && !o.cat){
    o.patterns=[...(o.regexp||[])]
    if(o.file?.includes('-')){
      if(paths.includes('-'))reject('标准输入不能同时用于模式和正文')
      const body=readFileSync(0,'utf8')
      if(Buffer.byteLength(body)>96*1024)reject('标准输入模式过长，请用 -f FILE')
      const lines=body.split(/\r?\n/)
      if(lines.at(-1)==='')lines.pop()
      o.patterns.push(...lines)
      o.file=o.file.filter(v=>v!=='-')
      if(!o.patterns.length&&!o.file.length)o.file=['/dev/null']
    }
    const pipe=o.field && paths.length===1 && paths[0]==='-'
    const explicitField=o.field && paths.length && existsSync(resolve(o.pack||'.',paths[0].split('!/')[0]))
    if(!o.patterns.length && !o.file?.length && !o.recipe && !o.ref && !o.id && paths.length && !pipe && !explicitField)o.patterns.push(paths.shift())
    if(!o.patterns.length && !o.file?.length && (o.recipe||o.ref||o.field)){
      if(o['invert-match'])reject('-v 需要明确的正文模式 -e 或 -f')
      o.projected=true
    }
    if(!o.projected&&!o.patterns.length && !o.file?.length)reject('缺少搜索词，使用 mcrg --help 查看示例')
    if(o.patterns.some(s=>s.includes('\0') || !o.multiline && (/[\n\r]/.test(s) || !o['fixed-strings'] && /\\[Az]/.test(s))))reject('多行或文件首尾锚点请用 -U')
  }
  o.paths=paths.length?paths:['.']
  return o
}

export async function run(args,{write=s=>process.stdout.write(s),diagnose=s=>process.stderr.write(s),report=()=>{}}={}) {
  const begin=performance.now()
  const o=parse(args)
  if(o.help){write(help+'\n');return 0}
  if(o['type-list']){write('mcrg: '+typeList+'\n'+rg(['--type-list']).toString());return 0}
  const state={
    bytes:0,archives:0,documents:0,nested:0,binary:0,issues:[],matchedFiles:0,matches:0,errors:0,limited:false,write,
    warn(msg){this.errors++;if(this.errors<=20)this.issues.push(msg);if(this.errors<=6)diagnose('mcrg: '+msg+'\n')}
  }
  if(o.input||o.output){state.unresolved=0;state.examples=[]}
  const groups=new Map()
  const collect=(doc)=>{
    if(o.ids){
      const id=doc.resource?.id
      if(id && !o.quiet)write(o.json?JSON.stringify({kind:'id',id,path:doc.path})+'\n':id+(o.null?'\0':'\n'))
      return true
    }
    if(!o['group-by'])return false
    const recipeType=doc.recipeType
    const key=o['group-by']==='type'?(typeof recipeType==='string'?recipeType:'(unknown)'):
      o['group-by']==='namespace'?doc.resource?.id?.replace(/^#/,'').split(':')[0]??'(unscoped)':
      doc.path.includes('!/')?doc.path.split('!/')[0]:'(loose)'
    groups.set(key,(groups.get(key)??0)+1)
    return true
  }
  if(o.files || o.cat){
    for(const d of sources(o,o.paths,state)){
      if(o.cat){
        if(d.name.endsWith('.class'))throw Error('用 -t class 查询常量，不能直接显示二进制内容')
        write(d.data)
      } else if(!o.quiet&&!collect(d))write(o.json?JSON.stringify({kind:'file',path:d.path,size:d.size,resource:d.resource})+'\n':d.path+(o.null?'\0':'\n'))
      state.matches++
      if(o.quiet || state.matches>=o.limit){state.limited=true;break}
    }
  }else{
    const search=matcher(o,state,collect)
    const docs=projectAll(sources(o,o.paths,state),o,state)
    await search(docs)
  }
  const scanComplete=!state.errors&&!state.limited
  const complete=scanComplete&&!state.unresolved
  if(!o.quiet)for(const [key,count] of [...groups].sort((a,b)=>b[1]-a[1]||a[0].localeCompare(b[0]))){
    write(o.json?JSON.stringify({kind:'group',by:o['group-by'],key,count,complete})+'\n':key+'\t'+count+'\n')
  }
  if(state.errors>6)diagnose('mcrg: 另有 '+(state.errors-6)+' 条读取错误\n')
  const {write:ignored,warn,...stats}=state
  if(o.ref)stats.scope='json-references'
  else if(o.recipe)stats.scope='direct-recipe-declarations'
  if(o.ref||o.recipe)stats.scanComplete=scanComplete
  if(state.unresolved&&!o.stats&&!o.quiet){
    const example=state.examples[0]
    diagnose('mcrg: '+state.unresolved+' 份配方含用途待查的引用，未计入对应槽位。用 -t recipe --ref '+example.ref+
      ' 查看全部位置，例如 '+JSON.stringify(example.path+'#'+example.location)+'\n')
  }
  if(o['group-by'])stats.groups=groups.size
  stats.ms=Math.round(performance.now()-begin)
  stats.complete=complete
  report(stats)
  if(o.stats)diagnose(JSON.stringify(stats)+'\n')
  return state.errors||state.unresolved?2:state.matches?0:1
}

export async function main() {
  if(printVersion('mcrg'))return
  process.stdout.on('error',err=>{if(err.code==='EPIPE')process.exit(0);throw err})
  try{process.exitCode=await run(process.argv.slice(2))}
  catch(err){
    const code=err.code && !err.message.includes(err.code)?err.code+' ':''
    process.stderr.write('mcrg: '+code+err.message+'\n')
    process.exitCode=2
  }
}
if(import.meta.main)await main()
