import {fail, integer} from '../common/cli.mjs'
import {allowed, required, argumentsFor, request, emit} from './args.mjs'

const commands={
  status:[],pause:['seconds','lease'],step:['ticks','lease'],resume:['lease'],
  speed:['rate','seconds','lease','center','radius','dimension'],command:['text','as'],reload:['scope']
}
export function controlRequest(name,options={}){
  if(!Object.hasOwn(commands,name))fail('usage','使用 mcctl --help 查看可用操作')
  const a={...options}
  allowed(a,commands[name])
  if(name==='step'||name==='resume')required(a,'lease')
  if(a.seconds!==undefined)a.seconds=integer(a.seconds,'seconds',1,600)
  if(a.ticks!==undefined)a.ticks=integer(a.ticks,'ticks',1,200)
  if(name==='speed'){
    required(a,'rate')
    a.rate=integer(a.rate,'rate',2,32)
    if(a.center!==undefined||a.radius!==undefined||a.dimension!==undefined){
      required(a,'center','radius')
      if(!Array.isArray(a.center)||a.center.length!==3||!a.center.every(Number.isSafeInteger))
        fail('usage','--center 需要三个整数坐标')
      a.radius=integer(a.radius,'radius',0,32)
      if(a.dimension!==undefined&&(typeof a.dimension!=='string'||!a.dimension.trim()))fail('usage','--dimension 需要维度 ID')
    }
  }
  if(name==='command'){
    required(a,'text')
    if(!a.text.trim()||/[\u0000-\u001f\u007f]/.test(a.text))fail('usage','一次只接受一条命令')
    if(a.as!==undefined&&!['console','player'].includes(a.as))fail('usage','--as console 或 --as player')
  }
  if(name==='reload'){
    if(!['resources','data','plugins'].includes(a.scope))fail('usage','请选择 reload data、resources 或 plugins')
    return ['control.'+a.scope,{}]
  }
  return ['control.'+name,a]
}
export function ctlClient(call){
  const ctl=Object.fromEntries(Object.keys(commands).map(name=>[name,async a=>call(...controlRequest(name,a))]))
  async function held(start,run,action){
    if(typeof run!=='function')fail('usage','需要回调函数')
    const {lease}=await start()
    let error
    try{return await run(action(lease))}
    catch(e){error=e;throw e}
    finally{
      try{await ctl.resume({lease})}
      catch(e){if(!error)throw e}
    }
  }
  ctl.withPaused=(run,{seconds=60}={})=>held(()=>ctl.pause({seconds}),run,
    lease=>({lease,step:(ticks=1)=>ctl.step({ticks,lease}),renew:()=>ctl.pause({seconds,lease})}))
  ctl.withSpeed=(options,run)=>{
    const settings={...options}
    if(settings.lease!==undefined)fail('usage','withSpeed 自行管理租约')
    return held(()=>ctl.speed(settings),run,lease=>({lease,renew:()=>ctl.speed({...settings,lease})}))
  }
  return ctl
}
export async function main(args){
  const parsed=argumentsFor(args,Object.values(commands).flat(),{timeout:95000})
  if(parsed.help){
    console.log([
      'mcctl status [--session DIR]',
      'mcctl command "time query daytime" [--as console|player]',
      'mcctl reload data|resources|plugins',
      'mcctl speed --rate 4 [--seconds 60] [--center "[0,64,0]" --radius 2] [--dimension ID] [--lease TOKEN]',
      'mcctl pause [--seconds 60] [--lease TOKEN]',
      'mcctl step [--ticks 1] --lease TOKEN',
      'mcctl resume --lease TOKEN',
      '倍率为 2 到 32 的整数。指定范围时只加速其中正在运行的方块实体。resume 或租约到期恢复正常。'
    ].join('\n'))
    return
  }
  const {positionals:[op,arg,...extra],payload}=parsed
  if(extra.length)fail('usage','多余参数，请将整条命令放在引号内')
  if(arg!==undefined){
    const key=op==='command'?'text':op==='reload'?'scope':op==='step'?'ticks':op==='speed'?'rate':null
    if(!key||payload[key]!==undefined)fail('usage','多余或重复的参数 '+arg)
    payload[key]=arg
  }
  const result=await request(parsed,...controlRequest(op,payload))
  emit(result)
  if(op==='reload'&&result.completed===false)return 1
}
