import { writeFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { fail, integer } from '../common/cli.mjs'
import { allowed, required, argumentsFor, request, emit } from './args.mjs'

const entities='id text uuid center radius limit offset dimension'
const pinned='ref pos'
const play={
  plugin:['plugin.play','id params','id'],
  device:['input.state','id'],input:['input.sequence','sequence frame confirm','sequence'],
  bind:['input.sequence','id ticks frame confirm','id'],move:['input.sequence','direction ticks sprint sneak jump confirm','direction ticks'],
  walk:['input.walk','to maxTicks tolerance confirm','to'],
  observe:['observe'], player:['player.read'], stack:['player.stack','hand slot nbt'],
  select:['player.select','index','index'],inventory:['player.inventory'],
  aim:['player.lookAt',pinned+' point'],turn:['player.turn','yaw pitch'],
  use:['player.use','ref point hand'],attack:['player.attack','ref uuid'],respawn:['player.respawn'],
  screen:['screen.read','text kind limit offset'],menu:['menu.read'],hud:['hud.read','ref point'],
  capture:['hud.capture','frame ref point out since sinceFrame'],
  click:['screen.click','ref frame x y button'],scroll:['screen.scroll','frame x y amount','frame x y amount'],
  drag:['screen.drag','frame path button','frame path'],
  type:['screen.type','ref text','ref text'],key:['screen.key','ref key','ref key'],close:['screen.close','ref','ref'],
  slot:['menu.click','ref mode','ref'],
  at:['block.read',pinned+' dimension'],blocks:['world.blocks','center radius where limit offset dimension','center radius'],
  providers:['world.providers'],inspect:['block.inspect',pinned+' refs select dimension','select'],
  simulate:['block.simulate',pinned+' request dimension','request'],
  surface:['block.surface',pinned+' face uv','face uv'],
  entities:['world.entities',entities],players:['world.players',entities],
}
export const playMethods=Object.keys(play)
const fields=s=>s?s.split(' '):[]
function one(a,...keys){
  if(keys.filter(k=>a[k]!==undefined).length!==1)fail('usage','需要且只能指定一个 '+keys.join(' / '))
}
export function playRequest(name,values={}){
  if(!Object.hasOwn(play,name))fail('usage','用 mcplay 动作 [参数]，见 mcplay --help')
  let [op,options,needs]=play[name]
  const a={...values}
  allowed(a,fields(options))
  required(a,...fields(needs))
  if(name==='bind'||name==='move'){
    const {id,direction,ticks,confirm,frame,sprint,sneak,jump}=a
    if(name==='move'&&!['forward','back','left','right'].includes(direction))fail('usage','移动方向为 forward、back、left、right')
    if(sprint&&sneak)fail('usage','不能同时冲刺和潜行')
    const bindings=name==='bind'?[id]:[sneak&&'key.sneak',sprint&&'key.sprint',jump&&'key.jump','key.'+direction].filter(Boolean)
    const sequence=ticks===undefined?[{type:'tap',binding:id}]:[
      ...bindings.map(binding=>({type:'down',binding})),
      {type:'wait',ticks:integer(ticks,'ticks',1,160)},
      ...bindings.reverse().map(binding=>({type:'up',binding}))
    ]
    return [op,{sequence,...(frame?{frame}:{}),...(confirm?{confirm:true}:{})}]
  }
  if(name==='input'&&(!Array.isArray(a.sequence)||a.sequence.length<1||a.sequence.length>64))fail('usage','需要 1 到 64 个动作')
  if(name==='walk'&&(!Array.isArray(a.to)||a.to.length!==3||!a.to.every(Number.isFinite)))fail('usage','--to 需要三个有限坐标')
  if(name==='stack'&&(a.slot!==undefined||a.hand!==undefined))one(a,'slot','hand')
  if(name==='turn'&&a.yaw===undefined&&a.pitch===undefined)fail('usage','需要 --yaw 或 --pitch')
  if(name==='attack'&&a.ref!==undefined&&a.uuid!==undefined)fail('usage','--ref 与 --uuid 互斥')
  if(['at','surface','aim','simulate'].includes(name))one(a,'pos','ref')
  if(name==='inspect'){
    one(a,'ref','pos','refs')
    if(a.refs)op='world.inspect'
  }
  if(name==='capture'){
    delete a.out
    if(a.since===null)delete a.since
    if(a.since!==undefined&&(typeof a.since!=='string'||!/^[a-f0-9]{64}$/.test(a.since)))
      fail('usage','--since 需要上一张截图的 imageId')
    if(a.sinceFrame!==undefined)required(a,'frame')
    if(a.frame!==undefined){allowed(a,['frame','since','sinceFrame']);op='screen.capture'}
  }
  if(a.point!==undefined){
    required(a,'ref')
    if(name==='aim'||name==='use')op+='Point'
  }
  if(name==='click'){
    if(a.ref!==undefined)allowed(a,['ref'])
    else{required(a,'frame','x','y');op='screen.clickAt';a.button??='left'}
  }
  if(name==='drag')a.button??='left'
  return [op,a]
}
export function playResult(name,values,result){
  if(name==='capture'){
    const image=result.image??result
    if(image.skipped==='same_frame'){
      if(!values.frame||values.sinceFrame!==values.frame||image.frame!==values.frame||image.png!==undefined)
        fail('invalid_image','截图帧标识与请求不符')
      return result
    }
    if(image.unchanged){
      if(!values.since||image.imageId!==values.since||image.png!==undefined)fail('invalid_image','截图标识与请求不符')
      return result
    }
    if(typeof image.png!=='string')fail('missing_image','Host 没有返回 PNG')
    if(values.out===undefined){
      // Direct SDK access remains available. Logging/serializing a report
      // should never paste an entire PNG into the agent's context.
      const {png,...meta}=image
      Object.defineProperty(meta,'png',{value:png})
      return result.image?{...result,image:meta}:meta
    }
    const bytes=Buffer.from(image.png,'base64')
    if(bytes.length<8||bytes.readBigUInt64BE()!==0x89504e470d0a1a0an)fail('invalid_image','Host 返回了无效 PNG')
    const path=resolve(values.out)
    writeFileSync(path,bytes,{flag:'wx',mode:0o600})
    const {png,...meta}=image
    const saved={...meta,path,bytes:bytes.length}
    return result.image?{...result,image:saved}:saved
  }
  return result
}
export function playClient(call){
  const last=new Map()
  return Object.fromEntries(playMethods.map(name=>[name,async (values={})=>{
    const stream=values.frame===undefined?'hud':'screen'
    if(name==='capture'&&values.since===undefined&&last.has(stream)){
      const {imageId,frame}=last.get(stream)
      values={since:imageId,...(stream==='screen'&&frame?{sinceFrame:frame}:{}),...values}
    }
    const result=await call(...playRequest(name,values))
    const out=playResult(name,values,result)
    if(name==='capture'){
      const {imageId,frame}=out.image??out
      if(imageId)last.set(stream,{imageId,frame})
    }
    return out
  }]))
}
export async function main(args){
  const parsed=argumentsFor(args,Object.values(play).flatMap(([,keys])=>fields(keys)))
  if(parsed.help){
    console.log('mcplay ACTION [--session DIR] [--args JSON]\n')
    const filter=args.find(key=>Object.hasOwn(play,key))
    for(const [name,[,options,needs]] of Object.entries(play)){
      if(filter&&filter!==name)continue
      const flags=fields(options).map(key=>{
        const flag='--'+key.replace(/[A-Z]/g,c=>'-'+c.toLowerCase())
        return fields(needs).includes(key)?flag:'['+flag+']'
      })
      console.log('  '+name.padEnd(13)+flags.join(' '))
    }
    console.log([
      '','  mcplay stack --hand main --nbt',
      '  mcplay stack --slot 12',
      '  mcplay at --pos "[3,64,5]"',
      '  mcplay blocks --center "[3,64,5]" --radius 4 --where \'{"hasBlockEntity":true}\'',
      '  mcplay aim --ref BLOCK_REF',
      '  mcplay observe',
      '  mcplay device --id key.inventory',
      '  mcplay bind --id key.inventory',
      '  mcplay move --direction forward --ticks 6',
      '  mcplay walk --to "[3.5,64,5.5]" --max-ticks 80',
      '  mcplay input --sequence \'[{"type":"tap","key":"e"}]\'',
      '  mcplay capture --out view.png [--since IMAGE_ID]',
      '  mcplay capture --frame FRAME --since-frame PREVIOUS_FRAME --out next.png',
      '  mcplay click --frame FRAME --x 50 --y 30',
      '  mcplay slot --ref SLOT_REF --mode shift'
    ].join('\n'))
    return
  }
  const {positionals:[action,...extra],payload}=parsed
  if(extra.length)fail('usage','多余的位置参数 '+extra[0])
  if(action==='capture')required(payload,'out')
  const result=await request(parsed,...playRequest(action,payload))
  emit(playResult(action,payload,result))
}
