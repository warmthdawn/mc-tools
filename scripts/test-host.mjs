import { join,delimiter } from 'node:path'
import { mkdtempDisposableSync,existsSync,mkdirSync,writeFileSync } from 'node:fs'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { setTimeout as delay } from 'node:timers/promises'
import { tmpdir } from 'node:os'
import assert from 'node:assert/strict'
import { minecraftHome,build,root,execute,jdk } from '../src/java/runtime.mjs'
import { libraries,compileJava } from './host.mjs'
import { integer,parse } from '../src/common/cli.mjs'
import { openTransport } from '../src/bench/transport.mjs'
import { devClient } from '../src/dev/check.mjs'
import { queryClient } from '../src/bench/query.mjs'

const {values:o}=parse(process.argv.slice(2),['mc-home','forge','serve'],['data-only'])
const deps=libraries(minecraftHome(o),o.forge)
const tmp=mkdtempDisposableSync(join(process.platform==='darwin'?'/tmp':tmpdir(),'bench-real-'))
const dir=join(tmp.path,'session')
const cp=[tmp.path,join(build,'mcbench.jar'),...deps.vanilla]
let processUnderTest
try{
  compileJava(['RuntimeSmoke','PluginSmoke'].map(name=>join(root,'host/test/'+name+'.java')),cp,tmp.path)
  const plugins=join(tmp.path,'local project','.mcbench','plugins')
  mkdirSync(plugins,{recursive:true})
  const env={minecraft:'1.20.1',loader:'forge',side:'client',mods:{}}
  const header='// mcbench '+JSON.stringify({id:'startup',api:1,side:'both',targets:[{minecraft:'1.20.1',loader:'forge',mods:{}}]})
  writeFileSync(join(plugins,'test.startup.mjs'),header+`
export default plugin=>{
    const method="value()Ljava/lang/String;"
    const select={methods:[method]}
    plugin.transform("dev.mcbench.PluginSmoke$Target",select,({methods})=>{
      const list=methods.find(m=>m.name+m.desc===method).instructions
      const at=list.findIndex(i=>i.op==="LDC" && i.value==="before")
      return at<0?null:{method,at,constant:"after"}
    })
    plugin.transform("dev.mcbench.PluginSmoke$Skipped",select,()=>null)
    plugin.transform("dev.mcbench.PluginSmoke$Broken",select,()=>({method,at:0,after:[{op:"POP"}]}))
  }`)
  const args=['-Xmx768m','-Djava.awt.headless=true','-Dmcbench.dir='+dir,'-Dmcbench.plugins='+plugins,
    '-Dmcbench.node='+process.execPath,'-Dmcbench.runtime='+join(root,'src/plugins/runtime.mjs'),
    '-Dmcbench.startup='+Buffer.from(JSON.stringify(env)).toString('base64'),
    '-javaagent:'+join(build,'mcbench-plugins.jar'),'-cp',cp.join(delimiter),'dev.mcbench.RuntimeSmoke']
  if(o['data-only']){
    console.log(execute(jdk(),[...args,'--data-only'],{cwd:tmp.path}))
  }else{
    const child=processUnderTest=spawn(jdk(),[...args,dir],{cwd:tmp.path})
    child.stderr.pipe(process.stderr)
    child.stdout.pipe(process.stdout)
    for(let n=0;n<600&&!existsSync(join(dir,'ready'))&&child.exitCode===null;n++)await delay(100)
    assert.ok(existsSync(join(dir,'ready')),'Host did not start')
    const transport=await openTransport(dir)
    try{
      const query=queryClient(transport.call)
      const result=await query.server.item({tag:'demo:test'})
      assert.deepEqual(result.rows.map(x=>x.id).sort(),['minecraft:iron_ingot','minecraft:quartz'])
      const call=(...args)=>JSON.parse(execute(process.execPath,[join(root,'bin/mcquery'),'--session',dir,...args]))
      const recipe=call('server','recipe','--id','demo:iron_from_stone','--details').rows[0]
      assert.equal(recipe.duration,10)
      assert.equal(recipe.result.id,'minecraft:iron_ingot')
      assert.deepEqual(recipe.outputs,[recipe.result])
      assert.deepEqual(recipe.outputCoverage,{items:'single',fluids:'empty'})
      assert.equal(recipe.serializer,'minecraft:smelting')
      assert.equal((await query.server.recipe({output:'minecraft:iron_ingot',input:'minecraft:stone'})).rows[0].id,'demo:iron_from_stone')
      assert.equal(call('server','recipe','--input','minecraft:stone','--output','minecraft:iron_ingot','--type','minecraft:smelting').rows.length,1)
      const miss=call('server','recipe','--id','demo:iron_from_stone','--output','minecraft:gold_ingot')
      assert.equal(miss.rows.length,0)
      assert.equal(miss.partial,false)
      assert.equal(miss.skipped,0)
      const hit=await query.server.recipe({id:'demo:iron_from_stone',output:'minecraft:iron_ingot'})
      assert.equal(hit.partial,false)
      assert.deepEqual(hit.rows[0].outputCoverage,recipe.outputCoverage)
      assert.equal(recipe.ingredients[0].choices[0].id,'minecraft:stone')
      assert.equal(call('server','item','--id','demo:missing').rows.length,0)
      const smith=call('server','recipe','--input','minecraft:diamond_sword','--type','minecraft:smithing','--details')
      const sword=smith.rows.find(r=>r.id==='minecraft:netherite_sword_smithing')
      assert.equal(sword.matchedInput.role,'base')
      assert.equal(sword.result.id,'minecraft:netherite_sword')
      assert.deepEqual(sword.ingredients.map(i=>i.role),['template','base','addition'])
      const unknown=call('server','recipe','--input','minecraft:oak_planks','--unresolved','opaque_ingredients')
      assert.equal(unknown.view,'unresolved')
      assert.equal(unknown.rows.length,13)
      assert.ok(unknown.rows.every(row=>row.implementation&&row.reason==='opaque_ingredients'))
      const more=await query.server.recipe({input:'minecraft:netherite_ingot',type:'minecraft:smithing',details:true})
      assert.equal(more.rows.length,4)
      assert.ok(more.nextOffset>0)
      const second=await query.server.recipe({input:'minecraft:netherite_ingot',type:'minecraft:smithing',
        details:true,cursor:more.nextCursor})
      assert.equal(second.rows.length,4)
      assert.equal(new Set([...more.rows,...second.rows].map(row=>row.id)).size,8)
      const example=JSON.parse(execute(process.execPath,[join(root,'examples/recipe.ts'),
        'minecraft:netherite_sword_smithing','minecraft:diamond_sword'],{
        cwd:tmp.path,env:{...process.env,MCBENCH_DIR:dir,MC_PACK:join(tmp.path,'no-local-instance')}}))
      assert.equal(example.rows[0].matchedInput.role,'base')
      assert.equal(example.rows[0].result.id,'minecraft:netherite_sword')
      const dev=devClient(transport.call)
      const checks=await dev.check({files:{
        'data/demo/recipes/new.json':'{"type":"minecraft:smelting","ingredient":{"item":"minecraft:stone"},"result":"minecraft:iron_ingot"}',
        'data/demo/functions/new.mcfunction':'example\nunknown',
        'data/demo/tags/items/new.json':'{"values":["minecraft:iron_ingot"]}'}})
      assert.deepEqual(checks.files.map(x=>x.status),['passed','failed','passed'])
      assert.equal(checks.files[1].diagnostics[0].line,2)
      console.log('OK: real 1.20.1 registries, tags, RecipeManager, CLI and SDK')
      if(o.serve){
        const seconds=integer(o.serve,'--serve',1,3600)
        console.log('MCBENCH_DIR='+dir+'  ('+seconds+'s, Ctrl-C to close)')
        await new Promise(resolve=>{
          const timer=setTimeout(resolve,seconds*1000)
          const stop=()=>{clearTimeout(timer);resolve()}
          process.once('SIGINT',stop)
          process.once('SIGTERM',stop)
          child.once('exit',stop)
        })
      }
    }finally{transport.close()}
  }
}finally{
  if(processUnderTest?.exitCode===null){processUnderTest.kill();await once(processUnderTest,'exit')}
  tmp.remove()
}
