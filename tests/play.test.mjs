import {test} from 'node:test'
import assert from 'node:assert/strict'
import {mkdtempDisposableSync,readFileSync} from 'node:fs'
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
