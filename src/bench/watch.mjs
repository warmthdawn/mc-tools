import { fail, integer } from '../common/cli.mjs'
import { allowed, argumentsFor, emit } from './args.mjs'
import { openTransport } from './transport.mjs'

const keys=['after','stream','limit','wait','side','kind','where']
export function watchClient(call){
  async function read(options={}){
    allowed(options,keys)
    const a={...options}
    if(a.where!==undefined&&(!a.where||Array.isArray(a.where)||typeof a.where!=='object'))
      fail('bad_where','--where 需要事件 data 的 JSON 对象')
    if(typeof a.after==='object'&&a.after!==null){
      if(a.stream!==undefined&&a.stream!==a.after.stream)fail('usage','游标与事件流不匹配')
      a.stream=a.after.stream
      a.after=a.after.cursor
    }
    if(a.limit!==undefined)a.limit=integer(a.limit,'limit',1,256)
    if(a.wait!==undefined)a.wait=integer(a.wait,'wait',0,30000)
    if(a.after!==undefined)a.after=integer(a.after,'after',0,2147483647)
    return call('events.read',a)
  }
  async function* follow(options={}){
    let {signal,...args}=options
    args.wait=args.wait||3000
    while(!signal?.aborted){
      const batch=await read(args)
      args={...args,after:batch.cursor,stream:batch.stream}
      if(batch.rows.length||batch.dropped)yield batch
    }
  }
  return {mark:()=>call('events.mark',{}),read,follow}
}

export async function main(args){
  const parsed=argumentsFor(args,[...keys,'follow'],{timeout:35000})
  if(parsed.help){
    console.log([
      'mcwatch mark [--session DIR]',
      'mcwatch [read] [--after CURSOR --stream ID] [--kind block.use] [--side server] [--limit 64]',
      '               [--where JSON] [--wait 0..30000] [--follow] [--session DIR]',
      '  mcwatch --follow --kind player.hands',
      `  mcwatch --kind item.craft --where '{"stack":{"id":"minecraft:bread"}}' --limit 1`,
      '  mcwatch --after 42 --kind block --side server --wait 3000'
    ].join('\n'))
    return
  }
  const {positionals:[action='read',...extra],payload,directory,timeoutMs}=parsed
  if(extra.length||!['mark','read'].includes(action))fail('usage','使用 mcwatch mark 或 mcwatch read')
  if(action==='mark')allowed(payload)
  const {follow,...options}=payload
  const transport=await openTransport(directory,{timeoutMs})
  try{
    const watch=watchClient(transport.call)
    if(action==='mark')emit(await watch.mark())
    else if(follow)for await(const batch of watch.follow(options))emit(batch)
    else emit(await watch.read(options))
  }finally{transport.close()}
}
