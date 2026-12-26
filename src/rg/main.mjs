import { parseArgs } from 'node:util'
import { directRecipes } from './recipes.mjs'
import { matcher } from './match.mjs'
import { projectAll } from './project.mjs'
import { sources,typeList,rg } from './sources.mjs'
const help=`mcrg  静态检索文件与压缩包。运行时数据请用 mcquery，Java 符号请用 mcjava。

  mcrg [选项] PATTERN [PATH ...]           路径可为目录、文件、JAR、ZIP、包内路径或 -
  mcrg --files [-g GLOB] [-t TYPE] [PATH ...]
  mcrg --id create:crushing/gravel [PATH ...]  由 ID 查数据或资源文件，#ID 只查标签
  mcrg --cat 'mods/example.jar!/data/example/recipes/gear.json'
  mcrg [--input ID] [--output ID] [--recipe-type ID] [PATH ...]

  -e REGEX 可重复   -F 字面量   -i 忽略大小写   -S 智能大小写   -s 区分大小写
  -w 整词   -x 整行   -v 反选   -o 只显示匹配   -P PCRE2   -n 行号（默认）
  -N 无行号   --column 字节列   -I 无路径   -C/-A/-B N 上下文   -M N 列宽，0 不裁剪
  -g GLOB 路径筛选，! 排除   -t TYPE 类型   -T TYPE 排除类型   --type-list 类型表
  -l 文件名   -0 NUL 分隔文件名   -c 逐文件计数   -m N 每份上限   -q 静默
  --limit N 总命中上限   --json 每行一条 JSON   --stats 统计写入 stderr
  --pack DIR 或 MC_PACK  设置相对路径根目录，默认当前目录
  --nested 进入嵌套 JAR/ZIP   --no-ignore   --hidden
  --field '/results/*/chance'  JSON 字段，* 一层，** 多层，按值匹配
  -t class 查 .class 的 UTF-8 常量   --files -t class 列类名
  mcrg -C2 -g '*.js' 'ae2:quartz_fiber'
  mcrg --id ae2:item/quartz_fiber -t model --field 'textures/*'
  mcrg -t loot --field '**/condition' random_chance
退出码 0 命中，1 未命中，2 参数错误或读取不完整。详见 docs/mcrg.md`

const options={}
function flags(type,table,multiple=false) {
  for(const pair of table.split(/\s+/)){
    const [name,short]=pair.split(':')
    options[name]={type,...(short?{short}:{}),multiple}
  }
}
flags('boolean','help:h fixed-strings:F ignore-case:i case-sensitive:s smart-case:S word-regexp:w line-regexp:x invert-match:v pcre2:P only-matching:o')
flags('boolean','no-heading no-config max-columns-preview')
flags('boolean','files cat files-with-matches:l count:c null:0 quiet:q no-filename:I with-filename:H line-number:n no-line-number:N column json stats')
flags('boolean','hidden no-ignore nested type-list')
flags('string','glob:g type:t type-not:T regexp:e',true)
flags('string','pack limit max-count:m context:C after-context:A before-context:B max-columns:M color')
flags('string','field input output recipe-type id')

export function parse(args,env=process.env) {
  const {values:o,positionals:paths}=parseArgs({args,options,allowPositionals:true})
  if(o.help||o['type-list'])return o
  const reject=message=>{throw Error(message)}
  const integer=(key,def,min=0,max=Number.MAX_SAFE_INTEGER)=>{
    if(o[key]===undefined)return def
    const n=Number(o[key])
    if(!/^\d+$/.test(o[key]) || !Number.isSafeInteger(n) || n<min || n>max)reject('无效的 --'+key)
    return n
  }
  for(const [k,v] of Object.entries(o)) if(v==='')reject('--'+k+' 不能为空')
  o.pack??=env.MC_PACK
  const check=(...keys)=>keys.some(k=>o[k]!==undefined)
  if(o.id) {
    if(!/^#?[a-z0-9_.-]+:[a-z0-9_./-]+$/.test(o.id))reject('请用完整的 namespace:path 或 #namespace:path')
    if(o.cat)reject('--id 可用 -e 搜正文或 --field 查字段，不能和 --cat 合用')
    // Bare ID queries only visit directories. With an explicit projection
    // or pattern, filter filenames first and read only the selected bodies.
    if(!check('regexp','field','input','output','recipe-type'))o.files=true
  }
  const unique=(...keys)=>{if(keys.filter(k=>o[k]).length>1)reject('不能组合 '+keys.map(k=>'--'+k).join('、'))}
  unique('files','cat')
  unique('ignore-case','smart-case','case-sensitive')
  unique('count','files-with-matches','only-matching')
  unique('no-filename','with-filename')
  unique('line-number','no-line-number')
  unique('invert-match','only-matching')
  if(o.color && o.color!=='never' && o.color!=='auto')reject('当前只支持无颜色输出')
  if(o.null && (!o.files && !o['files-with-matches'] || o.json))reject('-0 仅用于 --files 或 -l 的文本输出')
  if(o.field && (o.files||o.cat))reject('--field 需要 JSON 文件')
  if(check('input','output','recipe-type')){
    if(o.files||o.cat||o.field)reject('配方条件与当前模式不兼容')
    o.recipe={}
    if(o.input)o.recipe.input=o.input
    if(o.output)o.recipe.output=o.output
    if(o['recipe-type'])o.recipe.type=o['recipe-type']
    directRecipes([],o.recipe)
  }
  const lineFlags=check('regexp','context','after-context','before-context','fixed-strings','only-matching','column','invert-match','max-count')
  if((o.files||o.cat) && (lineFlags || o.count || o['files-with-matches']))reject('列路径或原文模式不接受行匹配选项')
  if(o.cat && (paths.length!==1 || check('json','glob','type','type-not','quiet','limit','line-number','nested')))reject('--cat 只接受一个确切文本路径')
  o.limit=integer('limit',Infinity,1)
  o.maxCount=integer('max-count',Infinity,1)
  o.maxColumns=integer('max-columns',480)
  const ctx=integer('context',0,0,10000)
  o.before=integer('before-context',ctx,0,10000)
  o.after=integer('after-context',ctx,0,10000)
  if(!o.files && !o.cat){
    o.patterns=o.regexp||[]
    const pipe=o.field && paths.length===1 && paths[0]==='-'
    if(!o.patterns.length && !o.recipe && !o.id && paths.length && !pipe)o.patterns.push(paths.shift())
    if(!o.patterns.length && (o.recipe || o.field))o.patterns.push('')
    if(!o.patterns.length)reject('缺少搜索词，使用 mcrg --help 查看示例')
    if(o.patterns.some(s=>/[\n\r\0]/.test(s) || !o['fixed-strings'] && /\\[Az]/.test(s)))reject('仅支持单行匹配，文件首尾锚点不可用')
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
  if(o.files || o.cat){
    for(const d of sources(o,o.paths,state)){
      if(o.cat){
        if(d.name.endsWith('.class'))throw Error('用 -t class 查询常量，不能直接显示二进制内容')
        write(d.data)
      } else if(!o.quiet)write(o.json?JSON.stringify({kind:'file',path:d.path,size:d.size,resource:d.resource})+'\n':d.path+(o.null?'\0':'\n'))
      state.matches++
      if(o.quiet || state.matches>=o.limit){state.limited=true;break}
    }
  }else{
    const search=matcher(o,state)
    const docs=projectAll(sources(o,o.paths,state),o,state)
    await search(docs)
  }
  if(state.errors>6)diagnose('mcrg: 另有 '+(state.errors-6)+' 条读取错误\n')
  const {write:ignored,warn,...stats}=state
  stats.ms=Math.round(performance.now()-begin)
  stats.complete=!stats.errors && !stats.limited
  report(stats)
  if(o.stats)diagnose(JSON.stringify(stats)+'\n')
  return state.errors?2:state.matches?0:1
}

export async function main() {
  process.stdout.on('error',err=>{if(err.code==='EPIPE')process.exit(0);throw err})
  try{process.exitCode=await run(process.argv.slice(2))}
  catch(err){
    const code=err.code && !err.message.includes(err.code)?err.code+' ':''
    process.stderr.write('mcrg: '+code+err.message+'\n')
    process.exitCode=2
  }
}
if(import.meta.main)await main()
