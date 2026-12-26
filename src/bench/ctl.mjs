import {fail, integer} from '../common/cli.mjs'
import {allowed, required, argumentsFor, request, emit} from './args.mjs'

const commands={
  status:[],pause:['seconds','lease'],step:['ticks','lease'],resume:['lease'],
  command:['text','as'],reload:['scope']
}
export function controlRequest(name,options={}){
  if(!Object.hasOwn(commands,name))fail('usage','使用 mcctl --help 查看可用操作')
  const a={...options}
  allowed(a,commands[name])
  if(name==='step'||name==='resume')required(a,'lease')
  if(a.seconds!==undefined)a.seconds=integer(a.seconds,'seconds',1,600)
  if(a.ticks!==undefined)a.ticks=integer(a.ticks,'ticks',1,200)
  if(name==='command'){
    required(a,'text')
    if(!a.text.trim()||/[\u0000-\u001f\u007f]/.test(a.text))fail('usage','一次只接受一条命令')
    if(a.as!==undefined&&!['console','player'].includes(a.as))fail('usage','--as console 或 --as player')
  }
  if(name==='reload'){
    if(!['resources','data'].includes(a.scope))fail('usage','请选择 reload data 或 reload resources')
    return ['control.'+a.scope,{}]
  }
  return ['control.'+name,a]
}
export function ctlClient(call){
  const ctl=Object.fromEntries(Object.keys(commands).map(name=>[name,async a=>call(...controlRequest(name,a))]))
  ctl.withPaused=async (run,{seconds=60}={})=>{
    if(typeof run!=='function')fail('usage','withPaused 需要回调函数')
    const {lease}=await ctl.pause({seconds})
    let error
    try{return await run({lease,step:(ticks=1)=>ctl.step({ticks,lease}),renew:()=>ctl.pause({seconds,lease})})}
    catch(e){error=e;throw e}
    finally{
      try{await ctl.resume({lease})}
      catch(e){if(!error)throw e}
    }
  }
  return ctl
}
export async function main(args){
  const parsed=argumentsFor(args,Object.values(commands).flat(),{timeout:95000})
  if(parsed.help){
    console.log([
      'mcctl status [--session DIR]',
      'mcctl command "time query daytime" [--as console|player]',
      'mcctl reload data|resources',
      'mcctl pause [--seconds 60] [--lease TOKEN]',
      'mcctl step [--ticks 1] --lease TOKEN',
      'mcctl resume --lease TOKEN',
      '暂停仅覆盖 ServerLevel.tick。未续期的租约到期自动恢复。'
    ].join('\n'))
    return
  }
  const {positionals:[op,arg,...extra],payload}=parsed
  if(extra.length)fail('usage','多余参数，请将整条命令放在引号内')
  if(arg!==undefined){
    const key=op==='command'?'text':op==='reload'?'scope':op==='step'?'ticks':null
    if(!key||payload[key]!==undefined)fail('usage','多余或重复的参数 '+arg)
    payload[key]=arg
  }
  emit(await request(parsed,...controlRequest(op,payload)))
}
