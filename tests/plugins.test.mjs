import {test} from 'node:test'
import assert from 'node:assert/strict'
import {mkdtempDisposableSync,writeFileSync,symlinkSync} from 'node:fs'
import {join} from 'node:path'
import {tmpdir} from 'node:os'
import {load,metadata,mismatch} from '../src/plugins/runtime.mjs'
import {queryClient} from '../src/bench/query.mjs'
import {playClient} from '../src/bench/play.mjs'

const forge={minecraft:'1.20.1',loader:'forge',mods:{sample:'one'}}
const neo={minecraft:'1.21.1',loader:'neoforge',mods:{sample:['two','three']}}
const env={...forge,side:'client',loaderVersion:'47.4.16'}
const manifest={api:1,id:'demo',side:'both',targets:[forge,neo]}
const source=(m,code)=>'// mcbench '+JSON.stringify(m)+'\n'+code

test('target tuples do not mix loader, game and mod versions, or silently treat unknown as compatible',()=>{
  const m=metadata(source(manifest,''))
  assert.equal(mismatch(m,env),null)
  assert.equal(mismatch(m,{...neo,mods:{sample:'three'},side:'server'}),null)
  for(const changes of [{minecraft:'1.21.1'},{loader:'neoforge'},{mods:{sample:'three'}},{mods:{}},{mods:{sample:null}}])
    assert.ok(mismatch(m,{...env,...changes}))
  assert.equal(mismatch({...m,api:2},env).reason,'api')
  assert.equal(mismatch({...m,side:'server'},env).reason,'side')
  assert.ok(mismatch({...m,targets:[{...forge,loaderVersion:'47.4.20'}]},env))
  assert.throws(()=>metadata(source({...m,targets:[{...forge,mods:{sample:'*'}}]},'')))
  assert.throws(()=>metadata(source({...m,targets:[{...forge,mod:{}}]},'')))
})

test('skipped modules never import, startup transforms require a separate phase, TS uses Node itself',async()=>{
  using dir=mkdtempDisposableSync(join(tmpdir(),'mc plugins '))
  const file=n=>join(dir.path,n)
  const skipped="import './this-file-cannot-be-imported.mjs'"
  writeFileSync(file('mismatch.mjs'),source({...manifest,targets:[neo]},skipped))
  writeFileSync(file('early.startup.mjs'),source({...manifest,id:'early'},'export default p=>p.transform("demo.Test",{methods:["a()V"]},()=>null)'))
  writeFileSync(file('enabled.mts'),source(manifest,[
    "import {basename} from 'node:path'",
    'export default (p:any)=>p.query("fixture:strip",{description:"basename",select:{}},',
    '  async (row:object,{path}:{path:string})=>({file:basename(path)}))'
  ].join('\n')))
  const {description,callbacks}=await load(dir.path,env)
  assert.equal(description.skipped[0].reason,'platform')
  assert.equal(description.declarations.length,1)
  assert.deepEqual(await callbacks.get('query fixture:strip')({},{path:'a/b'}),{file:'b'})
  assert.equal((await load(dir.path,env,true)).description.declarations[0].kind,'transform')
  symlinkSync(file('enabled.mts'),file('link.mts'))
  await assert.rejects(load(dir.path,env),/regular file/)
})

test('registered queries and player observations route through fixed operations only',async()=>{
  const call=async (op,args)=>[op,args]
  assert.deepEqual(await queryClient(call).plugin('sample:meta',{page:1}),['plugin.query',{id:'sample:meta',params:{page:1}}])
  assert.deepEqual(await playClient(call).plugin({id:'sample:meter',params:{page:1}}),['plugin.play',{id:'sample:meter',params:{page:1}}])
  await assert.rejects(queryClient(call).plugin('control.command'))
  await assert.rejects(playClient(call).plugin({id:'sample:meter',target:'anything'}))
})

test('startup files have an independent opt-in and fingerprint, including failed reads',async()=>{
  using dir=mkdtempDisposableSync(join(tmpdir(),'mc phases '))
  const file=join(dir.path,'phase.startup.mjs')
  const runtime=join(dir.path,'live.mjs')
  writeFileSync(runtime,source(manifest,'export default p=>p.hud("demo:live",{select:{}})'))
  writeFileSync(file,source(manifest,'export default p=>{}'))
  const a=(await load(dir.path,env,true)).description
  writeFileSync(runtime,source(manifest,'export default p=>p.hud("demo:other",{select:{}})'))
  assert.equal((await load(dir.path,env,false,true)).description.fingerprint,a.fingerprint)
  writeFileSync(file,source(manifest,'export default p=>{ /* edited */ }'))
  assert.notEqual((await load(dir.path,env,false,true)).description.fingerprint,a.fingerprint)
  symlinkSync(runtime,join(dir.path,'bad.startup.mjs'))
  const regular=(await load(dir.path,env)).description
  assert.equal(regular.startupError,undefined)
  assert.equal(regular.declarations[0].id,'demo:other')
  const tracked=(await load(dir.path,env,false,true)).description
  assert.equal(tracked.startupError.file,'bad.startup.mjs')
  assert.equal(tracked.declarations[0].id,'demo:other')
  await assert.rejects(load(dir.path,env,true),/regular file/)
})
