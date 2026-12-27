import { test } from 'node:test'
import assert from 'node:assert/strict'
import { queryClient,queryRequest } from '../src/bench/query.mjs'

test('session preserves runtime reader diagnostics and startup patch status',async()=>{
  const plugins={active:{'one.js':['block local:machine']},restartRequired:true,
    readerErrors:{'local:machine':{file:'one.js',line:3,message:'read failed'}}}
  const query=queryClient(async()=>({operations:['control.plugins'],plugins}))
  assert.deepEqual((await query.session()).plugins,plugins)
})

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
  assert.deepEqual(queryRequest('server','recipe',{id:'m:test',output:'m:ingot',details:true}),
    ['runtime.find',{kind:'recipe',id:'m:test',output:'m:ingot',details:true}])
  assert.deepEqual(queryRequest('server','recipe',{input:'fluid:m:steel',output:'m:ingot'}),
    ['runtime.find',{kind:'recipe',input:'fluid:m:steel',output:'m:ingot'}])
  assert.deepEqual(queryRequest('server','recipe',{input:'m:item',unresolved:'opaque_ingredients'}),
    ['runtime.find',{kind:'recipe',input:'m:item',unresolved:'opaque_ingredients'}])
  for(const key of ['type','serializer']){
    const filter={[key]:'m:machine',unresolved:key+'_unavailable'}
    assert.deepEqual(queryRequest('server','recipe',filter),['runtime.find',{kind:'recipe',...filter}])
  }
  for(const request of [{unresolved:'x'},{input:'m:a',unresolved:'x',details:true},{output:'m:gear',details:true,limit:17}])
    assert.throws(()=>queryRequest('server','recipe',request),{code:'bad_filter'})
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
    offsetMode:'recipeIds',nextOffset:a.offset?null:2048,nextCursor:a.offset?null:'first',rows:a.offset?[{id:'m:second'}]:[],
    scanned:2048,partial:true,skipped:1,unresolved:{opaque_output:1},hostReload:changed&&a.offset?2:1
  }))
  const page=await q.server.recipe({output:'m:item'})
  assert.equal(page.scanned,4096)
  assert.equal(page.rows[0].id,'m:second')
  assert.equal(page.unresolved.opaque_output,2)
  changed=true
  await assert.rejects(q.server.recipe({output:'m:item'}),{code:'stale_query'})
})

test('runtime details use the same filter across sparse pages and a small default budget',async()=>{
  const requests=[]
  const q=queryClient(async(op,a)=>{
    requests.push([op,a])
    const start=a.offset??0
    const row={id:'demo:'+start,matchedInput:{slot:1,role:'base'},result:{id:'demo:gear'}}
    return {source:'server.recipeManager',offsetMode:'recipeIds',nextOffset:start+2048,nextCursor:String(start+2048),
      rows:[row],scanned:2048,partial:false,skipped:0,unresolved:{},hostReload:7}
  })
  const response=await q.server.recipe({input:'demo:part',details:true})
  assert.equal(response.rows.length,4)
  assert.equal(response.nextOffset,8192)
  assert.equal(response.nextCursor,'8192')
  assert.deepEqual(requests.map(([,a])=>a.cursor),[undefined,'2048','4096','6144'])
  assert.throws(()=>queryRequest('server','recipe',{offset:2}),{code:'recipe_cursor_required'})
  assert.equal(response.rows[0].matchedInput.role,'base')
  assert.deepEqual(requests.map(([,a])=>a.limit),[undefined,3,2,1])
  assert.ok(requests.every(([op,a])=>op==='runtime.find'&&a.details&&a.input==='demo:part'))
})
