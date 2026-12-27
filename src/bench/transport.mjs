import { createConnection } from 'node:net'
import { lstatSync } from 'node:fs'
import { resolve,join } from 'node:path'
import { integer } from '../common/cli.mjs'

const fault=(code,message,detail)=>Object.assign(new Error(message||code),{code,detail})
const hints={
  stale_query:'配方表或筛选条件已变化，请丢弃旧页并从头查询',
  recipe_cursor_required:'请保留筛选条件并传入上一页的 nextCursor',
  virtual_input_required:'此动作需要用 mcenv client start --bench --virtual 启动独立测试客户端',
  plugins_disabled:'当前会话未启用项目插件。仅在可信开发副本中用 --bench --plugins 启动',
  unknown_plugin_operation:'请从 mcquery session 的 plugins.operations 选择已注册的查询或玩家观察',
  reader_error:'插件读取失败，请查看 mcquery session 的 plugins.readerErrors',
  shared_binding:'当前有多个有效绑定共用该键，用 mcplay device --id 查看。确认要发送同一个键时传 --confirm',
  modifier_required:'该绑定带修饰键，请用 mcplay device --id 查看后组合原始键序列',
  inactive_binding:'当前界面没有可用的同名绑定，请先用 mcplay device --id 核对',
  stale_frame:'界面帧已改变，请通过 mcplay screen 获取最新的 frame',
  unbalanced_input:'同一输入序列中的 down 与 up 必须配对',
  no_local_world:'客户端还没有进入本地单人世界',
  not_private_singleplayer:'需要未向局域网开放的本地单人世界',
  script_adapter_unavailable:'缺少脚本适配器，请用 mcquery session 检查当前 Host 注册的脚本引擎',
  script_scope_unavailable:'脚本阶段还没有可用的运行时作用域',
  unknown_script_symbol:'请使用当前阶段的已注册名称，可从 events、globals 或 classes 的结果继续查 membersOf',
  viewer_unavailable:'当前客户端没有所选查看器或对应 Host 扩展',
  unsupported:'Host 未提供这项操作，先用 mcquery session 查看能力',
  stale_ref:'引用已失效，请重新观察或查询',
  unconfirmed:'动作可能已送达，请先复查当前状态',
  world_changed:'世界或玩家已变化，请重新观察'
}

async function connect(directory,timeoutMs){
  integer(timeoutMs,'timeoutMs',1,300000)
  if(!directory)throw fault('session_required','请用 --session DIR 或 MCBENCH_DIR 指定 Host，可用 mcenv session -C DIR 定位')
  const dir=resolve(directory),path=join(dir,'game.sock')
  try{
    const stat=lstatSync(dir)
    if(!stat.isDirectory() || stat.uid!==process.getuid?.() || (stat.mode&0o077)!==0)
      throw fault('private_session_required','需要当前用户私有的 Host 目录')
    const socket=lstatSync(path)
    if(!socket.isSocket() || socket.uid!==stat.uid)throw fault('invalid_session','目录中的 game.sock 不是当前用户的套接字')
  }catch(e){
    if(e.code==='ENOENT')throw fault('host_unavailable','未找到 Host 套接字 '+path)
    throw e
  }
  const socket=createConnection({path})
  socket.setEncoding('utf8')
  let connected=false,closed=false,id=0,pending,buffer=''
  socket.once('connect',()=>{connected=true})
  function close(code='closed'){
    if(closed)return
    closed=true
    if(pending){
      clearTimeout(pending.timer)
      if(pending.op==='session.open'){
        const reason=code==='EPERM'||code==='EACCES'?'当前进程没有连接本机 Host 套接字的权限':
          code==='ECONNREFUSED'?'Host 没有监听此套接字，请核对会话是否仍在运行':'Host 握手未完成'
        pending.reject(fault(code,reason+'，未发送游戏操作',
          {op:pending.op,connected,operationSent:false,directory:dir}))
      }else pending.reject(fault(code,'连接中断或请求超时，操作结果未知',{op:pending.op,delivery:'unknown'}))
      pending=null
    }
    socket.destroy()
  }
  socket.on('error',err=>close(err.code||'socket_error'))
  socket.on('close',()=>close('disconnected'))
  socket.on('data',chunk=>{
    buffer+=chunk
    if(buffer.length>24*1024*1024)return close('oversized_reply')
    const at=buffer.indexOf('\n')
    if(at<0)return
    if(!pending||at!==buffer.length-1)return close('unexpected_frame')
    let response
    try{response=JSON.parse(buffer)}catch{return close('malformed_reply')}
    buffer=''
    if(response?.id!==pending.id || (!response.error&&!Object.hasOwn(response,'result')))return close('reply_mismatch')
    const job=pending
    pending=null
    clearTimeout(job.timer)
    if(response.error){
      const code=response.error.code
      job.reject(fault(code,hints[code]??code,{op:job.op,...response.error}))
    }else job.resolve(response.result)
  })
  function request(op,args,deadline){
    if(closed)throw fault('session_closed','连接已关闭',{sent:false})
    const frame=JSON.stringify({id:id+1,op,args})+'\n'
    if(Buffer.byteLength(frame)>4*1024*1024)throw fault('request_too_large','请求超过 4 MiB',{sent:false})
    id++
    return new Promise((resolve,reject)=>{
      pending={id,op,resolve,reject,timer:setTimeout(()=>close('response_timeout'),deadline)}
      socket.write(frame)
    })
  }
  try{
    const hello=await request('session.open',{version:1},timeoutMs)
    if(hello.version!==1)throw fault('incompatible_protocol')
    return {request,close,directory:dir,instance:hello.instance,closed:()=>closed}
  }catch(e){close();throw e}
}

export async function openTransport(directory=process.env.MCBENCH_DIR,{timeoutMs=15000}={}){
  let current=await connect(directory,timeoutMs)
  const {directory:dir,instance}=current
  let closed=false,tail=Promise.resolve(),generation=0
  async function reconnect(deadline){
    if(closed||!instance)throw fault('session_closed','连接已关闭',{sent:false})
    const fresh=await connect(dir,deadline)
    if(closed||fresh.instance!==instance){
      fresh.close()
      throw fault(closed?'session_closed':'host_changed','Host 已关闭或更换，需重新确认实例',{sent:false})
    }
    current=fresh
  }
  async function send(op,args,deadline,epoch){
    if(closed||epoch!==generation)throw fault('session_closed','之前的请求状态未知，后续排队操作已取消',{sent:false})
    if(current.closed())await reconnect(deadline)
    try{return await current.request(op,args,deadline)}
    catch(e){
      if(e.detail?.delivery==='unknown'){
        generation++
        // An event read is non-destructive and the stream identity fences a new world.
        if(!closed && instance && op==='events.read' && args.stream && Number.isInteger(args.after)
           && ['disconnected','ECONNRESET','EPIPE'].includes(e.code)){
          await reconnect(deadline)
          return current.request(op,args,deadline)
        }
      }
      throw e
    }
  }
  function call(op,args={},options={}){
    const deadline=integer(options.timeoutMs??timeoutMs,'timeoutMs',1,300000)
    const payload=structuredClone(args),epoch=generation
    const result=tail.then(()=>send(op,payload,deadline,epoch))
    tail=result.catch(()=>{})
    return result
  }
  return {call,close(){closed=true;current.close()},directory:dir}
}
