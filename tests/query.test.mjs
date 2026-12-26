import { test } from 'node:test'
import assert from 'node:assert/strict'
import { queryClient,queryRequest } from '../src/bench/query.mjs'

test('server, JEI and EMI are explicit sources, no automatic retry on empty response',async ()=>{
  const seen=[]
  const query=queryClient(async(op,args)=>{seen.push([op,args]);return {rows:[]}})
  await query.server.item({tag:'#forge:ingots'})
  await query.server.recipe({id:'m:test'})
  await query.jei.recipe({output:'m:ingot'})
  await query.emi.recipe({input:'fluid:m:steel'})
  assert.deepEqual(seen,[
    ['runtime.find',{registry:'minecraft:item',kind:'entry',tag:'forge:ingots'}],
    ['runtime.find',{kind:'recipe',id:'m:test'}],
    ['recipes.find',{viewer:'jei',output:'m:ingot'}],
    ['recipes.find',{viewer:'emi',input:{fluid:'m:steel'}}]
  ])
  assert.deepEqual(queryRequest('server','recipe',{input:'#m:ores',output:'m:ingot',type:'m:machine',serializer:'m:melt'}),
    ['runtime.find',{kind:'recipe',input:'#m:ores',output:'m:ingot',type:'m:machine',serializer:'m:melt'}])
  assert.throws(()=>queryRequest('server','recipe',{id:'m:test',output:'m:ingot',details:true}),{code:'bad_filter'})
  for(const side of ['server','client']){
    const args={id:'test:demo.json',content:true}
    assert.deepEqual(queryRequest(side,'resource',args),[side+'.resource',args])
  }
  assert.throws(()=>queryRequest('client','stack',{hand:'off',id:'m:ingot'}))
  assert.throws(()=>queryRequest('server','at',{pos:[1,2,3],ref:'b1'}))
  assert.throws(()=>queryRequest('emi','recipe',{includeHidden:true,output:'m:ingot'}))
})
test('registered mappings retain declared context, independent of current screen',async ()=>{
  const query=queryClient(async()=>({rows:[
    {id:'a',label:'用途',key:'key.keyboard.u',context:'IN_GAME'},
    {id:'b',label:'其他',key:'key.keyboard.u',context:'GUI'}]}))
  const {rows}=await query.client.bindings({text:'用途'})
  assert.equal(rows.length,1)
  assert.equal(rows[0].sharedKey[0].id,'b')
  assert.equal(rows[0].sharedKey[0].context,"GUI")
})

test('environment queries have no player, world, screen or held-item selectors',async()=>{
  const q=queryClient(async()=>({mode:'integrated',focus:{},tick:99,world:true}))
  for(const key of ['stack','target','player','hud','screen','menu','surface'])assert.equal(q.client[key],undefined)
  for(const key of ['players','entities','at','blocks','inspect','simulate'])assert.equal(q.server[key],undefined)
  assert.throws(()=>queryRequest('client','item',{hand:'main'}))
  assert.throws(()=>queryRequest('client','item',{}))
  assert.deepEqual(queryRequest('client','item',{id:'m:ingot'}),['client.item',{id:'m:ingot'}])
  const session=await q.session()
  assert.equal(session.focus,undefined)
  assert.equal(session.tick,undefined)
})

test('query script APIs by stage, root and method without evaluating candidate code',async()=>{
  const q=queryClient(async(op,args)=>[op,args])
  assert.deepEqual(await q.kubejs.members({of:'ServerEvents.recipes',id:'remove'}),
    ['kubejs.members',{of:'ServerEvents.recipes',id:'remove'}])
  assert.deepEqual(await q.kubejs.recipe({id:'create:mixing'}),['kubejs.recipe',{id:'create:mixing'}])
  assert.deepEqual(await q.crt.brackets({stage:'tags'}),['crt.brackets',{stage:'tags'}])
  assert.throws(()=>queryRequest('kubejs','members',{}),{code:'missing_argument'})
  assert.throws(()=>queryRequest('kubejs','events',{stage:'invalid'}),{code:'bad_stage'})
  assert.throws(()=>queryRequest('kubejs','globals',{content:'throw Error()'}))
})

test('runtime mixin metadata is opt-in on selected implementations',()=>{
  assert.deepEqual(queryRequest('server','item',{id:'m:ingot',mixins:true}),
    ['runtime.find',{kind:'entry',registry:'minecraft:item',id:'m:ingot',mixins:true}])
  assert.deepEqual(queryRequest('server','recipe',{id:'m:dust',mixins:true,details:true}),
    ['server.recipe',{id:'m:dust',mixins:true}])
  assert.throws(()=>queryRequest('server','tag',{mixins:true}))
})

test('registered third-party providers are callable, unadvertised actions are never forwarded',async()=>{
  const seen=[]
  const query=queryClient(async(op,args)=>{
    if(op==='session.describe')return {mode:'test',scripts:{sample:{topics:['bindings'],defaultStage:'build'}},
      operations:['sample.bindings','player.attack'],recipeViewers:['catalog'],hostReload:4,directory:'/instance'}
    seen.push([op,args])
    return {rows:[]}
  })
  assert.equal((await query.session()).directory,'/instance')
  await query.script('sample','bindings',{stage:'build',id:'run'})
  await query.viewer('catalog',{input:'m:gear'})
  await assert.rejects(query.script('player','attack'),{code:'unsupported'})
  assert.deepEqual(seen,[['sample.bindings',{stage:'build',id:'run'}],
    ['recipes.find',{viewer:'catalog',input:'m:gear'}]])
})

test('sparse recipe pages share a bounded cursor and reject reloads mid-query',async()=>{
  let changed=false
  const q=queryClient(async(op,a)=>({
    offsetMode:'recipeIds',nextOffset:a.offset?null:2048,rows:a.offset?[{id:'m:second'}]:[],
    scanned:2048,partial:true,skipped:1,unresolved:{opaque_output:1},hostReload:changed&&a.offset?2:1
  }))
  const page=await q.server.recipe({output:'m:item'})
  assert.equal(page.scanned,4096)
  assert.equal(page.rows[0].id,'m:second')
  assert.equal(page.unresolved.opaque_output,2)
  changed=true
  await assert.rejects(q.server.recipe({output:'m:item'}),{code:'stale_query'})
})
