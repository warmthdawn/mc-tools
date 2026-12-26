import {test} from 'node:test'
import assert from 'node:assert/strict'
import {mkdtempDisposableSync,existsSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {join,delimiter} from 'node:path'
import {once} from 'node:events'
import {createServer} from 'node:net'
import {setTimeout as delay} from 'node:timers/promises'
import {spawn} from 'node:child_process'
import {root,minecraftHome,dependency,jdk} from '../src/java/runtime.mjs'
import {compileJava} from '../scripts/host.mjs'
import {mcbench} from 'mc-tools'
import {openTransport} from '../src/bench/transport.mjs'

test('private Host accepts independent clients and queues operations without replaying input',async t=>{
  const tmp=mkdtempDisposableSync(join(process.platform==='darwin'?'/tmp':tmpdir(),'bench-wire-'))
  const dir=join(tmp.path,'session')
  t.after(()=>tmp.remove())
  const gson=dependency('gson',minecraftHome())
  compileJava(['host/src/Wire.java','host/src/Events.java','host/test/WireSmoke.java'].map(p=>join(root,p)),[gson],tmp.path)
  const child=spawn(jdk(),['-cp',[tmp.path,gson].join(delimiter),'dev.mcbench.WireSmoke',dir],{cwd:tmp.path})
  let errors='', ready=false
  child.stdout.on('data',b=>{if(b.toString().includes('listening'))ready=true})
  child.stderr.on('data',b=>errors+=b)
  t.after(async()=>{if(child.exitCode===null){child.kill();await once(child,'exit')}})
  for(let i=0;i<100&&!ready&&child.exitCode===null;i++)await delay(30)
  assert.ok(ready&&existsSync(join(dir,'game.sock')),errors)
  const a=await openTransport(dir)
  t.after(()=>a.close())
  const b=await openTransport(dir)
  t.after(()=>b.close())
  const payload='👋'.repeat(40000)
  const values=await Promise.all([a.call('echo',{message:payload}),a.call('echo',{message:'two'})])
  assert.equal(values[0].message,payload)
  assert.equal(values[1].call,2)
  assert.equal((await b.call('session.describe')).calls,2)
  await assert.rejects(a.call('uncertain'),e=>e.detail.sent===true)
  await assert.rejects(a.call('nope'),{code:'unsupported'})
  assert.equal((await a.call('session.describe')).calls,2)
  const {cursor,stream}=await b.call('events.mark')
  const events=b.call('events.read',{after:cursor,stream,wait:4000})
  await a.call('publish',{x:3})
  assert.equal((await events).rows[0].data.x,3)
  const host=await mcbench.connect({session:dir})
  t.after(()=>host.close())
  const mark=await host.watch.mark()
  const waiting=host.watch.read({after:mark,wait:3000})
  await host.query.session()
  await a.call('publish',{x:4})
  assert.equal((await waiting).rows[0].data.x,4)
})

test('transport distinguishes a dropped handshake from a dropped operation',async t=>{
  const tmp=mkdtempDisposableSync(join(process.platform==='darwin'?'/tmp':tmpdir(),'bench-open-'))
  let first=true
  const server=createServer(socket=>{
    socket.once('data',()=>{
      if(first){first=false;socket.end();return}
      socket.write(JSON.stringify({id:1,result:{version:1}})+'\n')
      socket.once('data',()=>socket.end())
    })
  })
  t.after(()=>{server.close();tmp.remove()})
  server.listen(join(tmp.path,'game.sock'))
  await once(server,'listening')
  await assert.rejects(openTransport(tmp.path),e=>e.detail.operationSent===false&&e.detail.delivery===undefined)
  const active=await openTransport(tmp.path)
  await assert.rejects(active.call('player.use'),e=>e.detail.delivery==='unknown'&&e.detail.op==='player.use')
})
