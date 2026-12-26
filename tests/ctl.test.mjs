import {test} from 'node:test'
import assert from 'node:assert/strict'
import {join,delimiter} from 'node:path'
import {tmpdir} from 'node:os'
import {mkdtempDisposableSync} from 'node:fs'
import {root,minecraftHome,dependency,jdk,execute} from '../src/java/runtime.mjs'
import {compileJava} from '../scripts/host.mjs'
import {controlRequest,ctlClient} from '../src/bench/ctl.mjs'

test('only the lease owner may step, dimensions share a tick and stale leases expire',()=>{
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
})
