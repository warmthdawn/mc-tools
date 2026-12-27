import {test} from 'node:test'
import assert from 'node:assert/strict'
import {existsSync,mkdtempDisposableSync,readFileSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {playClient,playRequest,playResult} from '../src/bench/play.mjs'

test('held items and world locations are Play operations',async()=>{
  const play=playClient(async(op,args)=>[op,args])
  assert.deepEqual(await play.stack({hand:'off',nbt:true}),['player.stack',{hand:'off',nbt:true}])
  assert.deepEqual(await play.stack({slot:0}),['player.stack',{slot:0}])
  assert.deepEqual(await play.at({pos:[-1,60,2]}),['block.read',{pos:[-1,60,2]}])
  assert.throws(()=>playRequest('stack',{id:'mod:item'}))
  assert.throws(()=>playRequest('stack',{hand:'main',slot:0}))
  assert.throws(()=>playRequest('at',{pos:[1,2,3],ref:'old'}))
  assert.equal(playRequest('inspect',{refs:['b1','b2'],select:{}})[0],'world.inspect')
})
test('guarded clicks and use preserve the exact references and reject ambiguous input',()=>{
  const filter={kind:'button',text:'options',limit:2,offset:1}
  assert.deepEqual(playRequest('screen',filter),['screen.read',filter])
  assert.throws(()=>playRequest('screen',{id:'mod:item'}))
  const a={ref:'b1',point:{face:'up',local:[.5,1,.5],tolerance:1/64}}
  assert.deepEqual(playRequest('use',a),['player.usePoint',a])
  assert.deepEqual(playRequest('aim',a),['player.lookAtPoint',a])
  assert.throws(()=>playRequest('use',{point:a.point}))
  assert.throws(()=>playRequest('click',{x:1,y:4}))
  assert.throws(()=>playRequest('click',{ref:'w',frame:'f',x:1,y:4}))
  assert.equal(playRequest('click',{frame:'f',x:2,y:1})[0],'screen.clickAt')
  assert.equal(playRequest('slot',{ref:'s',mode:'shift'})[0],'menu.click')
})
test('PNG destinations stay local and captures cannot overwrite a file',()=>{
  const tmp=mkdtempDisposableSync(join(tmpdir(),'play-'))
  try{
    const out=join(tmp.path,'shot.png')
    assert.deepEqual(playRequest('capture',{out,frame:'frame-1'}),['screen.capture',{frame:'frame-1'}])
    const data={image:{png:'iVBORw0KGgo=',frame:'hud'}}
    assert.equal(playResult('capture',{out},data).image.path,out)
    assert.equal(readFileSync(out).length,8)
    assert.throws(()=>playResult('capture',{out},data),{code:'EEXIST'})
  }finally{tmp.remove()}
})

test('same pixels skip the duplicate file and image payload, independent of frame and HUD',async()=>{
  const tmp=mkdtempDisposableSync(join(tmpdir(),'play-'))
  const png='iVBORw0KGgo=',id='a'.repeat(64)
  const play=playClient(async(op,a)=>{
    assert.equal(a.out,undefined)
    const image=a.since===id?{imageId:id,unchanged:true}:{imageId:id,unchanged:false,png}
    return op==='screen.capture'?image:{hit:null,image}
  })
  try{
    const out=join(tmp.path,'again.png')
    const first=await play.capture({frame:'f1'})
    assert.equal(first.png,png)
    assert(!JSON.stringify(first).includes(png))
    assert.deepEqual(await play.capture({frame:'f2',out}),{imageId:id,unchanged:true})
    assert(!existsSync(out))
    const hud=await play.capture()
    assert.equal(hud.image.png,png)
    assert(!JSON.stringify(hud).includes(png))
    assert((await play.capture()).image.unchanged)
    assert.equal((await play.capture({frame:'f2',since:null,out})).path,out)
    assert.throws(()=>playRequest('capture',{since:'frame-2'}))
    assert.throws(()=>playResult('capture',{since:id},{imageId:'other',unchanged:true}))
  }finally{tmp.remove()}
})

test('screen capture verifies the frame and skips an unchanged layout before reading pixels',async()=>{
  const calls=[]
  const play=playClient(async(op,a)=>{
    calls.push(a)
    assert.equal(op,'screen.capture')
    return a.sinceFrame===a.frame?{frame:a.frame,skipped:'same_frame'}:
      {frame:a.frame,imageId:'b'.repeat(64),png:'iVBORw0KGgo='}
  })
  await play.capture({frame:'f1'})
  assert.equal((await play.capture({frame:'f1'})).skipped,'same_frame')
  assert((await play.capture({frame:'f1',since:null})).png)
  assert.deepEqual(calls[2],{frame:'f1'})
  assert.throws(()=>playRequest('capture',{sinceFrame:'f1'}))
})

test('virtual movement holds paired bindings for bounded ticks and retains explicit shared-key approval',()=>{
  const [op,a]=playRequest('move',{direction:'forward',sprint:true,ticks:5,confirm:true})
  assert.equal(op,'input.sequence')
  assert.deepEqual(a.sequence,[
    {type:'down',binding:'key.sprint'},{type:'down',binding:'key.forward'},{type:'wait',ticks:5},
    {type:'up',binding:'key.forward'},{type:'up',binding:'key.sprint'}])
  assert.equal(a.confirm,true)
  assert.throws(()=>playRequest('move',{direction:'left',ticks:300}))
  assert.throws(()=>playRequest('walk',{to:[1,2]}))
  assert.throws(()=>playRequest('input',{sequence:[]}))
  assert.deepEqual(playRequest('bind',{id:'key.inventory'}),['input.sequence',{sequence:[{type:'tap',binding:'key.inventory'}]}])
})

