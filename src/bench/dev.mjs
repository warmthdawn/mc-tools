import {parse,fail,integer} from '../common/cli.mjs'
import {checkCandidates} from '../dev/check.mjs'
import {emit} from './args.mjs'
import {openTransport} from './transport.mjs'

async function input(){
  const chunks=[]
  let count=0
  for await(const row of process.stdin){
    if((count+=row.length)>8*1024*1024)fail('candidate_too_large','标准输入过大')
    chunks.push(row)
  }
  return Buffer.concat(chunks)
}
export async function main(args){
  const {values:o,positionals:[action,...paths]}=parse(args,['session','timeout-ms','stage','type','path','pack'],['offline','details'])
  if(o.help){
    console.log([
      'mcdev check PATH... [--session DIR] [--offline] [--stage server|client|startup] [--type TYPE]',
      'mcdev check - --path kubejs/server_scripts/recipes.js',
      'mcdev check scripts/example.zs --stage crafttweaker',
      'mcdev check assets data pack.mcmeta',
      '类型  kubejs crt mcfunction resource data json png 或 Host 注册的脚本引擎名',
      '--pack DIR 指定读取根目录，默认 MC_PACK 或当前目录   --details 展开通过的检查与引用',
      '检查只读候选。退出码 0 通过，1 有错误，2 调用失败，3 部分检查或当前不支持。'
    ].join('\n'))
    return
  }
  if(action!=='check'||!paths.length)fail('usage','使用 mcdev check 文件、目录或 - --path 逻辑路径')
  if(o.offline&&o.session)fail('usage','--offline 与 --session 互斥')
  if(paths.includes('-')&&paths.length!==1)fail('usage','标准输入不可与文件混用')
  const opts={details:!!o.details,pack:o.pack,path:o.path,type:o.type,stage:o.stage,...(paths[0]==='-'?{content:await input()}:{paths})}
  const dir=o.session??process.env.MCBENCH_DIR
  const host=!o.offline&&dir?await openTransport(dir,{timeoutMs:integer(o['timeout-ms']??30000,'timeout-ms',1,300000)}):null
  try{
    const result=await checkCandidates(opts,host?.call)
    emit(result)
    return result.status==='failed'?1:result.status==='passed'?0:3
  }finally{host?.close()}
}
