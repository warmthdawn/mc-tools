import {mcbench,mcrg,mcdev,mcjava,mcnbt,mcenv} from 'mc-tools'
import type {Host,PluginAPI,StartupPluginAPI} from 'mc-tools'

function readers(p:PluginAPI,early:StartupPluginAPI){
  p.block('demo:block',{select:{id:'$class',children:{from:'getEntries()',each:{name:'getName()'}}}},row=>({id:row.id}))
  p.recipe('demo:reader',{type:'demo.Test',select:{key:'$id'}})
  p.query('demo:name',{description:'name',select:{id:'$class'}},async row=>({name:row.id}))
  // @ts-expect-error a named query needs a description
  p.query('demo:missing',{select:{}})
  // @ts-expect-error a recipe reader needs a type
  p.recipe('demo:unbound',{select:{}})
  // @ts-expect-error no startup callbacks in the normal worker
  p.transform('demo.Test',{methods:['read()V']},()=>null)
  early.transform('demo.Test',{methods:['read()V']},({methods})=>methods.length===0?null:{method:'read()V',at:0,constant:'new'})
}
void readers

async function declarations(host:Host){
  const references=await mcrg.search({ref:['demo:a','demo:b'],type:'recipe'})
  references.rows[0]?.record.role
  references.rows[0]?.location
  const filtered=await mcrg.search({input:'demo:a',ids:true})
  filtered.examples?.[0]?.part
  const pack=await mcenv.inspect()
  const mods=await mcenv.mods({directory:pack.directory,id:'example'})
  if(mods.rows.length)await mcenv.mods({directory:pack.directory,jar:mods.rows[0].file})
  await host.query.server.resource({id:'demo:recipes/test.json',content:true})
  const uses=await host.query.server.recipe({input:'minecraft:oak_planks',details:true})
  uses.rows[0]?.matchedInput?.slot
  uses.rows[0]?.matchedInput?.hasNbt
  uses.rows[0]?.matchedOutput?.snbt
  uses.rows[0]?.preview?.id
  if(uses.nextCursor)await host.query.server.recipe({input:'minecraft:oak_planks',details:true,cursor:uses.nextCursor})
  uses.rows[0]?.ingredients?.[0]?.choices
  if(uses.unresolved?.opaque_ingredients)await host.query.server.recipe({input:'minecraft:oak_planks',unresolved:'opaque_ingredients'})
  const mark=await host.watch.mark()
  await host.watch.read({after:mark,kind:'block.use',where:{pos:[1,2,3]}})
  await host.ctl.withPaused(async ({step})=>step(2))
  await host.play.stack({hand:'main',nbt:true})
  await mcenv.client.plan({bench:true,plugins:true})
  await mcenv.server.plan({bench:true,plugins:'project/.mcbench/plugins'})
  const updated=await host.ctl.reload({scope:'plugins'})
  updated.plugins.error?.line?.toFixed()
  const live=await host.query.session()
  live.plugins?.startup?.[0]?.status
  // @ts-expect-error Only a scope is accepted over the wire.
  await host.ctl.reload({scope:'plugins',source:'throw 1'})
  await host.query.client.item({id:'minecraft:stone'})
  await host.query.kubejs.members({of:'ServerEvents.recipes',id:'remove'})
  // @ts-expect-error A lookup has no hand selector.
  await host.query.client.item({hand:'main'})
  // @ts-expect-error World locations are read by Play.
  await host.query.server.at({pos:[0,0,0]})
  // @ts-expect-error The instance owner must supply a run ID.
  await mcenv.client.stop({directory:'here'})
  // @ts-expect-error A candidate cannot be supplied without a logical path.
  await mcdev.check({content:'...'})
  const item=mcnbt.parse('{a: 1L}').root
  mcnbt.encode(item)
  mcnbt.diff(item,item).rows[0]?.before?.snbt
  mcjava.callers('A#field',{paths:['mod.jar']})
  return mcbench.connect()
}
void declarations
