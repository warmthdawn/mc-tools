import {test} from 'node:test'
import assert from 'node:assert/strict'
import {join,delimiter} from 'node:path'
import {tmpdir} from 'node:os'
import {mkdtempDisposableSync} from 'node:fs'
import {root,minecraftHome,dependency,jdk,execute} from '../src/java/runtime.mjs'
import {compileJava} from '../scripts/host.mjs'
import {controlRequest,ctlClient} from '../src/bench/ctl.mjs'

test('clock scheduling, regional passes, shared dimension ticks and lease expiry',()=>{
  const tmp=mkdtempDisposableSync(join(tmpdir(),'clock-'))
  try{
    const gson=dependency('gson',minecraftHome())
    compileJava(['host/src/Events.java','host/src/Wire.java','host/src/LevelClock.java','host/test/ClockSmoke.java'].map(p=>join(root,p)),[gson],tmp.path)
    execute(jdk(),['-cp',[tmp.path,gson].join(delimiter),'dev.mcbench.ClockSmoke'])
  }finally{tmp.remove()}
})
test('withPaused releases only its own lease when a script fails',async()=>{
  const seen=[]
  const ctl=ctlClient(async(op,a)=>{seen.push([op,a]);return {lease:'abc'}})
  await assert.rejects(ctl.withPaused(async({step})=>{await step(5);throw Error('test')}),/test/)
  assert.deepEqual(seen,[['control.pause',{seconds:60}],['control.step',{ticks:5,lease:'abc'}],['control.resume',{lease:'abc'}]])
  assert.throws(()=>controlRequest('resume',{}))
  assert.throws(()=>controlRequest('step',{lease:'a',ticks:201}))
  assert.throws(()=>controlRequest('command',{text:'a\nb'}))
  assert.deepEqual(controlRequest('reload',{scope:'resources'}),['control.resources',{}])
  assert.deepEqual(controlRequest('reload',{scope:'plugins'}),['control.plugins',{}])
  assert.throws(()=>controlRequest('reload',{scope:'./arbitrary.js'}))
})

test('speed rejects ambiguous scopes, guards ownership and restores on exceptions',async()=>{
  for(const a of [{},{rate:1},{rate:1.1},{rate:33},{rate:2,center:[0,64,0]},{rate:2,radius:0},
    {rate:2,dimension:'minecraft:overworld'},{rate:4,center:[2.5,3,4],radius:2}]){
    assert.throws(()=>controlRequest('speed',a))
  }
  const setting={rate:8,seconds:10,center:[2,3,4],radius:0}
  const seen=[]
  const ctl=ctlClient(async(op,args)=>{seen.push([op,args]);return {lease:'owner'}})
  await assert.rejects(ctl.withSpeed(setting,async({renew})=>{await renew();throw Error('test')}),/test/)
  assert.deepEqual(seen,[['control.speed',setting],['control.speed',{...setting,lease:'owner'}],
    ['control.resume',{lease:'owner'}]])
})
