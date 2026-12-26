import {execFile} from 'node:child_process'
import {promisify} from 'node:util'
import {join} from 'node:path'
import {run as search} from '../src/rg/main.mjs'
import {root} from '../src/java/runtime.mjs'
import {navigate,navigationOps} from '../src/java/main.mjs'
import {decompile} from '../src/java/decompile.mjs'
import {diff} from '../src/nbt/diff.mjs'
import {readNBT} from '../src/nbt/main.mjs'
import {binary,encode,at,types} from '../src/nbt/codec.mjs'
import {parseText,stringify} from '../src/nbt/text.mjs'
import {fail,integer} from '../src/common/cli.mjs'
import {openTransport} from '../src/bench/transport.mjs'
import {queryClient} from '../src/bench/query.mjs'
import {playClient} from '../src/bench/play.mjs'
import {watchClient} from '../src/bench/watch.mjs'
import {ctlClient} from '../src/bench/ctl.mjs'
import {devClient} from '../src/dev/check.mjs'

const execute=promisify(execFile)
const array=x=>Array.isArray(x)?x:x===undefined?[]:[x]
function options(o={}){
  if(!o||Array.isArray(o)||typeof o!=='object')fail('usage','选项需要对象')
  return Object.fromEntries(Object.entries(o).map(([name,v])=>{
    if(!/^[a-z][a-zA-Z0-9-]*$/.test(name))fail('usage','无效的参数名称 '+name)
    return [name.replace(/[A-Z]/g,c=>'-'+c.toLowerCase()),v]
  }))
}
function flags(o){
  const out=[]
  for(const [key,v] of Object.entries(options(o)))for(const value of array(v)){
    if(value===false||value===undefined)continue
    if(!['string','number','boolean'].includes(typeof value))fail('usage','无效的参数 '+key)
    out.push('--'+key+(value===true?'':'='+value))
  }
  return out
}
async function python(tool,command,o={},args=[]){
  if(!args.every(v=>typeof v==='string'))fail('usage','位置参数必须为字符串')
  const {auth,...opts}=o
  const needsLogin=tool==='mcenv'&&command[0]==='client'&&['start','restart'].includes(command[1])
  if(auth!==undefined&&!needsLogin)fail('usage','登录参数只用于客户端启动')
  if(needsLogin&&(!auth||typeof auth!=='object'))fail('session_stdin_required','客户端启动需要内存中的登录信息')
  const input=needsLogin?JSON.stringify(auth):undefined
  const argv=[join(root,'bin',tool),...command,...flags(opts),...(args.length?['--',...args]:[])]
  let output
  try{
    const job=execute(process.execPath,argv,{maxBuffer:32*1024*1024})
    job.child.stdin.on('error',()=>{})
    job.child.stdin.end(input)
    output=(await job).stdout
  }
  catch(e){if(!e.stdout)throw e;output=e.stdout}
  const data=JSON.parse(output)
  if(!data.ok&&data.error?.code!=='review_required')
    fail(data.error?.code??'command_failed',data.error?.message??data.error?.code??tool,data.error)
  return data
}
const get=(op,o,args)=>python('mcget',[op],o,args)
export const mcget={
  info:(id,o)=>get('info',o,[id]),match:(jar,o)=>get('match',o,[jar]),
  search:(text,o)=>get('search',o,[text]),versions:(project,o)=>get('versions',o,[project]),
  plan:(specs,o)=>get('plan',o,array(specs)),add:(specs,o)=>get('add',o,array(specs)),
  why:(plan,selector)=>get('why',{},[plan,selector]),show:(plan,o)=>get('show',o,[plan]),
  apply:(plan,o)=>get('apply',o,[plan])
}
const lifecycle=['init','plan','start','status','wait','stop','restart']
const envMethods=(side,more=[])=>Object.fromEntries([...lifecycle,...more].map(op=>[op,o=>python('mcenv',[side,op],o)]))
export const mcenv={
  inspect:o=>python('mcenv',['inspect'],o),mods:o=>python('mcenv',['mods'],o),
  diagnose:o=>python('mcenv',['diagnose'],o),
  list:o=>python('mcenv',['list'],o),session:o=>python('mcenv',['session'],o),host:o=>python('mcenv',['host'],o),
  client:envMethods('client'),
  server:{...envMethods('server',['install','config']),command:(line,o)=>python('mcenv',['server','command'],o,[line])}
}
export const mcrg={
  async search({paths=[],pattern,...opts}={}){
    const rows=[]
    let stats
    if(!pattern&&!opts.file&&!opts.ids&&opts.groupBy!=='type'&&!opts.id&&!opts.ref&&!opts.files&&!opts.regexp&&!opts.field&&!opts.input&&!opts.output&&!opts.recipeType)
      fail('usage','请指定搜索条件')
    const inputs=array(paths)
    const fieldOnly=opts.field&&!opts.id&&!pattern&&!opts.file&&!opts.regexp&&inputs.length>0&&inputs[0]!=='-'
    const args=['--json',...flags({...opts,regexp:pattern??opts.regexp??(fieldOnly?'^':undefined)}),'--',...inputs]
    const code=await search(args,{write:s=>rows.push(JSON.parse(s)),diagnose:()=>{},report:r=>stats=r})
    return {rows,code,...stats}
  },
  async cat(path,{pack}={}){
    const chunks=[]
    let stats
    const code=await search(['--cat',...flags({pack}),'--',path],{write:s=>chunks.push(Buffer.from(s)),diagnose:()=>{},report:r=>stats=r})
    if(code!==0)fail('read_failed','无法完整读取 '+path,stats?.issues)
    return Buffer.concat(chunks).toString('utf8')
  }
}
export const mcjava=Object.fromEntries(navigationOps.map(op=>[op,(symbol,{paths=[],...opts}={})=>
  navigate(op,symbol,array(paths),options(opts))]))
export const mcdecomp={read:(path,opts)=>decompile(path,options(opts))}
export const mcnbt={read:readNBT,diff,parse:parseText,stringify,encode,decode:bytes=>binary(Buffer.from(bytes)),at,types}
export const mcdev=devClient()

async function connect({session,timeoutMs=15000}={}){
  const timeout=integer(timeoutMs,'timeoutMs',1,300000)
  const host=await openTransport(session,{timeoutMs:timeout})
  let observer,closed=false
  const longCall=(op,args)=>host.call(op,args,{timeoutMs:Math.max(timeout,95000)})
  async function watch(op,args){
    if(closed)fail('session_closed','连接已关闭')
    observer??=openTransport(host.directory,{timeoutMs:Math.max(timeout,35000)})
    const connection=await observer
    if(closed){connection.close();fail('session_closed','连接已关闭')}
    return connection.call(op,args)
  }
  function close(){
    if(closed)return
    closed=true
    host.close()
    observer?.then(connection=>connection.close(),()=>{})
  }
  return {directory:host.directory,query:queryClient(host.call),play:playClient(host.call),
    ctl:ctlClient(longCall),dev:devClient(host.call),watch:watchClient(watch),close}
}
export const mcbench={connect}
