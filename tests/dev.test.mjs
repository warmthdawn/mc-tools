import {test} from 'node:test'
import {mkdtempDisposableSync,mkdirSync,writeFileSync} from 'node:fs'
import {join} from 'node:path'
import {tmpdir} from 'node:os'
import assert from 'node:assert/strict'
import {checkCandidates,devClient} from '../src/dev/check.mjs'

test('diagnostics identify JSON pointers, line and column, including duplicate keys',async()=>{
  const result=await checkCandidates({files:{'data/a/recipes/b.json':'{\n  "type": "b",\n  "type": "a"}',
    'bad.json':'{"x":}', 'assets/b/lang/zh_cn.json':'{"a/b":4}'}})
  assert.equal(result.status,'failed')
  const [a,b,c]=result.files.map(r=>r.diagnostics[0])
  assert.equal(a.line,3)
  assert.equal(a.pointer,'/type')
  assert.equal(b.column,6)
  assert.equal(c.pointer,'/a~1b')
})
test('candidate overlay resolves the new texture locally and other parents through the client',async()=>{
  const calls=[]
  const files={'assets/m/models/item/dust.json':'{"parent":"item/generated","textures":{"layer0":"m:item/dust"}}',
    'assets/m/textures/item/dust.png':Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=','base64')}
  const r=await checkCandidates({files},async(op,a)=>{
    calls.push([op,a.id])
    return op==='client.resource'?{found:true,selected:'base'}:{stage:'decode',diagnostics:[]}
  })
  assert.equal(r.status,'passed',JSON.stringify(r))
  assert.deepEqual(calls,[['dev.model',undefined],['client.resource','minecraft:models/item/generated.json']])
  assert.equal(r.files[0].checks.at(-1).refs[1].source,'candidate')
  assert.deepEqual(r.files[1].dimensions,[1,1])
})
test('unsupported engines and offline compilation are distinct from successful validation',async()=>{
  const opts={path:'kubejs/client_scripts/a.js',content:'1'}
  assert.equal((await checkCandidates(opts)).status,'unsupported')
  const dev=devClient(async(op,args)=>{
    assert.equal(op,'dev.kubejs')
    assert.equal(args.stage,'client')
    throw Object.assign(Error(),{code:'script_adapter_unavailable'})
  })
  assert.equal((await dev.check(opts)).status,'unsupported')
  await assert.rejects(checkCandidates({files:{'../out.json':'{}'}}),{code:'invalid_path'})
})
test('direct calls are matched against the same runtime schema as query, with advisory diagnostics',async()=>{
  const lookup={source:'kubejs',topic:'recipe',args:{id:'create:mixing'}}
  const dev=devClient(async(op,args)=>{
    if(op==='dev.kubejs')return {stage:'compile',diagnostics:[],references:[{lookup,arity:3,line:2,column:4}]}
    assert.equal(op,'kubejs.recipe')
    assert.deepEqual(args,lookup.args)
    return {rows:[{overloads:[{arity:2}]}]}
  })
  const r=await dev.check({path:'one.js',content:'example'})
  assert.equal(r.warnings,1)
  const d=r.files[0].diagnostics[0]
  assert.equal(d.line,2)
  assert.deepEqual(d.lookup,lookup)
  assert.deepEqual(d.arities,[2])
})
test('command and vanilla tag paths must match the running game without guessing mod registry folders',async()=>{
  for(const [minecraft,suffix] of [['1.20.1','s'],['1.21.1','']]){
    let sessions=0
    const wrong=suffix?'':'s'
    const result=await checkCandidates({files:{
      ['data/demo/function'+suffix+'/ok.mcfunction']:'say ok',
      ['packs/demo/data/demo/function'+wrong+'/bad.mcfunction']:'say bad',
      ['data/demo/tags/item'+suffix+'/valid.json']:'{"values":[]}',
      ['data/demo/tags/entity_type'+wrong+'/bad.json']:'{"values":[]}',
      'data/demo/tags/custom_mod/things/check.json':'{"values":[]}',
      'standalone.mcfunction':'say standalone'
    }}, async op=>{
      if(op==='session.describe'){sessions++;return {minecraft}}
      return {stage:'parse',source:'test',diagnostics:[]}
    })
    assert.equal(sessions,1)
    assert.deepEqual(result.files.flatMap(f=>f.diagnostics.map(d=>d.code)).sort(),['function_layout','tag_layout'])
  }
})
test('local syntax checks cannot silently substitute for Host-only data checks',async()=>{
  const result=await checkCandidates({files:{'data/demo/tags/items/example.json':'{"values":[]}'}})
  assert.equal(result.status,'partial')
  assert.equal(result.ok,false)
  assert.equal(result.skipped,1)
  assert.equal(result.files[0].skipped[0].reason,'no_host')
})

test('script suggestions are reusable scoped lookups and do not resolve a miss',async()=>{
  const args={id:'idd',stage:'server',of:'ServerEvents.recipes/custom'}
  const lookup={source:'kubejs',topic:'members',args}
  const result=await checkCandidates({content:'example',path:'one.js'},async(op,a)=>{
    if(op==='dev.kubejs')return {stage:'compile',references:[{lookup,arity:1,line:9,column:17}]}
    assert.equal(op,'kubejs.members')
    assert.deepEqual(a,args)
    return {rows:[],suggestions:['id']}
  })
  assert.equal(result.warnings,1)
  assert.equal(result.ok,false)
  assert.equal(result.status,'partial')
  const [issue]=result.files[0].diagnostics
  assert.deepEqual(issue.suggestions,[{id:'id',lookup:{...lookup,args:{...args,id:'id'}}}])
  assert.equal(issue.column,17)
  assert.equal(result.files[0].checks[0].references[0].resolved,false)
})
test('a missing or capped reference pass never silently passes',async()=>{
  for(const field of ['referencesUnavailable','referencesTruncated']){
    const result=await checkCandidates({content:'example',path:'one.js'},async()=>({[field]:true,stage:'compile'}))
    assert.equal(result.ok,false)
    assert.equal(result.status,'partial')
    assert.equal(result.skipped,1)
  }
})
test('member arities preserve fixed overloads and variable lower bounds',async()=>{
  const lookup={source:'kubejs',topic:'members',args:{id:'remove',of:'ServerEvents.recipes'}}
  const result=await checkCandidates({content:'example',path:'one.js'},async op=>op==='dev.kubejs'
    ?{stage:'compile',references:[{lookup,arity:0,line:1,column:1}]}
    :{rows:[{kind:'method',parameters:[{}]},{kind:'method',parameters:[{},{},{varargs:true}]}]})
  const [d]=result.files[0].diagnostics
  assert.equal(result.status,'partial')
  assert.equal(d.code,'member_arity')
  assert.deepEqual(d.arities,[1])
  assert.equal(d.variadicFrom,2)
  assert.equal(d.arity,0)
})

test('inline custom recipes use the serializer once, preserve the id and omit the literal from results',async()=>{
  const ref={lookup:{source:'kubejs',topic:'members',args:{id:'custom',of:'ServerEvents.recipes'}},
    arity:1,line:2,column:8,inlineRecipe:{type:'demo:bad',secret:'do-not-echo'},recipeId:'demo:new'}
  const ops=[]
  const result=await checkCandidates({path:'one.js',content:'sample'},async(op,args)=>{
    ops.push(op)
    if(op==='dev.kubejs')return {stage:'compile',references:[ref]}
    if(op==='kubejs.members')return {rows:[{kind:'method',parameters:[{}]}]}
    assert.equal(args.id,'demo:new')
    assert.equal(JSON.parse(args.content).type,'demo:bad')
    return {stage:'decode',diagnostics:[{code:'json_decode',message:'bad type'}]}
  })
  assert.deepEqual(ops,['dev.kubejs','kubejs.members','dev.recipe'])
  assert.equal(result.status,'partial')
  assert.equal(result.files[0].checks[1].syntheticId,false)
  assert.equal(result.files[0].diagnostics[0].line,2)
  assert.ok(!JSON.stringify(result).includes('do-not-echo'))
})
test('an object-only overload can accept a literal but never runs dynamic values',async()=>{
  const lookup={source:'kubejs',topic:'recipe',args:{id:'create:crushing'}}
  let decoded=0
  const dev=devClient(async(op,args)=>{
    if(op==='dev.kubejs')return {stage:'compile',references:[
      {lookup,arity:1,inlineRecipe:{results:[]}},{lookup,arity:1,dynamicRecipe:true}]}
    if(op==='kubejs.recipe')return {rows:[{overloads:[{arity:0},{arity:1,kind:'json'}]}]}
    decoded++
    assert.equal(op,'dev.recipe')
    assert.equal(JSON.parse(args.content).type,'create:crushing')
    return {stage:'decode',diagnostics:[]}
  })
  const result=await dev.check({path:'one.js',content:'example'})
  assert.equal(decoded,1)
  assert.equal(result.status,'partial')
  assert.equal(result.files[0].skipped[0].reason,'dynamic_recipe')
})

test('newly registered script languages work without a built-in checker',async()=>{
  const seen=[]
  const job=await checkCandidates({type:'sample',path:'scripts/start.sample',content:'source'},async (op,args)=>{
    if(op==='session.describe')return {operations:['dev.sample'],scripts:{
      sample:{suffix:'.sample',defaultStage:'init',topics:['events'],checker:true}
    }}
    seen.push([op,args.stage])
    return {source:'custom.compiler',stage:'compile',diagnostics:[]}
  })
  assert.equal(job.status,'passed')
  assert.deepEqual(seen,[['dev.sample','init']])
})

test('compact check results retain diagnostics and coverage but omit successful references',async()=>{
  const check=async details=>checkCandidates({details,path:'x.js',content:'example'},async op=>op==='dev.kubejs'
    ?{source:'compiler',stage:'compile',limits:['no_execution'],references:Array.from({length:8},(_,i)=>({
      lookup:{source:'kubejs',topic:'events',args:{id:'some.event'}},arity:1,line:i+1,column:2}))}
    :{rows:[{extra:'none'}]})
  const compact=await check(false),full=await check(true)
  assert.deepEqual(compact.files[0].diagnostics,full.files[0].diagnostics)
  assert.equal(compact.files[0].checks[0].references,8)
  assert.deepEqual(compact.files[0].checks[0].limits,['no_execution'])
  assert.ok(JSON.stringify(compact).length<JSON.stringify(full).length/2)
})

test('disk candidates use MC_PACK or its override and ignore similarly named ancestors',async t=>{
  const tmp=mkdtempDisposableSync(join(tmpdir(),'dev-pack-'))
  const old=process.env.MC_PACK
  t.after(()=>{if(old===undefined)delete process.env.MC_PACK;else process.env.MC_PACK=old;tmp.remove()})
  const file='data/test/recipes/iron.json'
  process.env.MC_PACK=join(tmp.path,'data','lab')
  const override=join(tmp.path,'assets','target')
  for(const pack of [process.env.MC_PACK,override]){
    mkdirSync(join(pack,'data/test/recipes'),{recursive:true})
    writeFileSync(join(pack,file),'{}')
  }
  for(const pack of [undefined,override]){
    const result=await checkCandidates({pack,paths:[file]})
    assert.equal(result.status,'failed')
    assert.equal(result.files[0].diskPath,join(pack??process.env.MC_PACK,file))
    assert.equal(result.files[0].path,file)
    assert.equal(result.files[0].diagnostics[0].code,'recipe_type')
  }
})
test('nested data packs and singular recipe folders never pass with only a JSON check',async()=>{
  for(const folder of ['recipe','recipes']){
    const path='config/loader/data/lab/data/demo/'+folder+'/data/sample.json'
    const good={path,content:'{"type":"demo:custom"}'}
    assert.equal((await checkCandidates({path,content:'{}'})).status,'failed')
    assert.equal((await checkCandidates(good)).status,'partial')
    const result=await checkCandidates(good,async(op,a)=>{
      assert.equal(op,'dev.recipe')
      assert.equal(a.id,'demo:data/sample')
      return {stage:'decode',diagnostics:[]}
    })
    assert.equal(result.files[0].resourceId,'demo:'+folder+'/data/sample.json')
  }
})

test('a checker failure stays with its file and preserves the other results',async()=>{
  const files={'missing.zs':'example','broken.zs':'example','good.zs':'example','invalid.zs':'example'}
  const result=await checkCandidates({files},async(op,args)=>{
    assert.equal(op,'dev.crt')
    if(args.path==='broken.zs')
      throw Object.assign(Error('driver_error'),{code:'driver_error',detail:{op,kind:'IllegalStateException'}})
    const diagnostics=args.path==='missing.zs'?[{code:'bracket_unavailable',severity:'warning',line:1,column:9,prefix:'tag'}]:
      args.path==='invalid.zs'?[{code:'zenscript_parse',severity:'error',line:3,column:1}]:[]
    return {source:'crt.zenscript',stage:'parse',diagnostics}
  })
  assert.equal(result.status,'failed')
  assert.deepEqual(result.files.map(f=>f.status),['partial','partial','passed','failed'])
  assert.equal(result.files[0].diagnostics[0].prefix,'tag')
  assert.equal(result.files[1].skipped[0].kind,'IllegalStateException')
  assert.equal(result.files[1].skipped[0].check,'dev.crt')
  assert.equal(result.files[3].diagnostics[0].line,3)
  await assert.rejects(checkCandidates({files},async()=>{
    throw Object.assign(Error('disconnected'),{code:'disconnected'})
  }),{code:'disconnected'})
})
test('failed lookups cannot mask a compiler error or cancel the next resource',async()=>{
  const lookup={source:'kubejs',topic:'members',args:{id:'remove',of:'ServerEvents.recipes'}}
  const files={'one.js':'bad','assets/demo/models/a.json':'{"parent":"demo:item/a"}',
    'assets/demo/models/b.json':'{"parent":"demo:item/b"}'}
  const result=await checkCandidates({files},async(op,a)=>{
    if(op==='dev.kubejs')return {stage:'compile',references:[{lookup,arity:1}],truncated:true,
      diagnostics:[{code:'rhino_compile',severity:'error',line:5,column:1}]}
    if(op==='dev.model')return {stage:'decode'}
    if(op==='client.resource'&&a.id==='demo:models/item/b.json')return {found:true,selected:'base'}
    if(!['kubejs.members','client.resource'].includes(op))assert.fail(op)
    throw Object.assign(Error('driver_error'),{code:'driver_error',detail:{op,kind:'UnsupportedOperationException'}})
  })
  assert.equal(result.status,'failed')
  assert.deepEqual(result.files.map(f=>f.status),['failed','partial','passed'])
  assert.equal(result.files[0].diagnostics[0].code,'rhino_compile')
  assert.equal(result.files[0].truncated,true)
  assert.equal(result.files[0].skipped[0].check,'kubejs.members')
  assert.equal(result.files[1].skipped[0].id,'demo:models/item/a.json')
  assert.equal(result.files[1].skipped[0].kind,'UnsupportedOperationException')
})
