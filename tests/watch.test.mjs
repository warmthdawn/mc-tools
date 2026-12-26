import { test } from 'node:test'
import assert from 'node:assert/strict'
import {join,delimiter} from 'node:path'
import {tmpdir} from 'node:os'
import {mkdtempDisposableSync} from 'node:fs'
import {root,minecraftHome,dependency,jdk,execute} from '../src/java/runtime.mjs'
import {compileJava} from '../scripts/host.mjs'
import {watchClient} from '../src/bench/watch.mjs'

test('Java event history reports gaps, paginates filtered events and invalidates old worlds',()=>{
  const tmp=mkdtempDisposableSync(join(tmpdir(),'events-'))
  try{
    const gson=dependency('gson',minecraftHome())
    compileJava(['host/src/Events.java','host/src/Wire.java','host/test/EventSmoke.java'].map(p=>join(root,p)),[gson],tmp.path)
    execute(jdk(),['-cp',[tmp.path,gson].join(delimiter),'dev.mcbench.EventSmoke'])
  }finally{tmp.remove()}
})
test('follow reads from a mark, preserves stream identity, exposes dropped records',async()=>{
  const seen=[]
  const watch=watchClient(async(op,args)=>{
    seen.push([op,args])
    return {stream:'world1',cursor:seen.length,rows:[],dropped:seen.length===2?2:0}
  })
  const mark=await watch.mark()
  for await(const batch of watch.follow({after:mark})){
    assert.equal(batch.dropped,2)
    break
  }
  assert.deepEqual(seen[1],['events.read',{after:1,stream:'world1',wait:3000}])
  const where={stack:{id:'minecraft:bread'}}
  await watch.read({after:mark,where})
  assert.deepEqual(seen[2],['events.read',{after:1,stream:'world1',where}])
  await assert.rejects(watch.read({where:[]}),{code:'bad_where'})
  await assert.rejects(watch.read({wait:99999}),{code:'usage'})
})
