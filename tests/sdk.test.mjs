import {test} from 'node:test'
import assert from 'node:assert/strict'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {mkdtempDisposableSync,mkdirSync,writeFileSync} from 'node:fs'
import {mcget,mcenv,mcrg,mcnbt,mcdev,mcbench} from 'mc-tools'

test('public SDK connects local discovery and effective file reads with spaced paths',async()=>{
  const tmp=mkdtempDisposableSync(join(tmpdir(),'sdk with spaces '))
  try{
    const pack=tmp.path
    mkdirSync(join(pack,'data/demo/recipes'),{recursive:true})
    const path='data/demo/recipes/test.json'
    const body='{"type":"example:test","results":[{"chance":0.12}]}'
    writeFileSync(join(pack,path),body)
    const inspected=await mcenv.inspect({directory:pack,mc:'1.20.1',loader:'forge'})
    assert.equal(inspected.target.loader,'forge')
    assert.deepEqual((await mcenv.mods({directory:pack,id:['a','b']})).rows,[])
    await assert.rejects(mcget.match(join(pack,'missing.jar'),{source:'mr',offline:true}),{code:'regular_archive_required'})
    const result=await mcrg.search({pack,id:'demo:test',field:'results/*/chance'})
    assert.equal(result.complete,true)
    const multi=await mcrg.search({pack,id:'demo:test',field:['type','results/*/chance']})
    assert.deepEqual(multi.rows.map(row=>row.record),['example:test',0.12])
    const direct=await mcrg.search({pack,paths:[path],field:'results/*/chance'})
    assert.equal(direct.rows[0].text,'0.12')
    await assert.rejects(mcenv.client.start({directory:pack}),{code:'session_stdin_required'})
    assert.equal(result.rows[0].text,'0.12')
    assert.equal(await mcrg.cat(result.rows[0].path,{pack}),body)
    assert.deepEqual((await mcenv.host({directory:pack})).installed,[])
    await assert.rejects(mcenv.mods({jar:join(pack,'missing.jar')}),e=>Boolean(e.code&&e.detail))
    assert.equal((await mcdev.check({path,content:body})).status,'partial')
    await assert.rejects(mcbench.connect({session:join(pack,'missing')}),{code:'host_unavailable'})
  }finally{tmp.remove()}
})
test('edited binary tags encode the edited value and validate child types',()=>{
  const {root}=mcnbt.decode(mcnbt.encode(mcnbt.parse('{value:9007199254740993L,x:[I;1,2]}').root))
  mcnbt.at(root,'/value').value=3n
  const changed=mcnbt.decode(mcnbt.encode(root))
  assert.equal(mcnbt.at(changed.root,'/value').value,3n)
  mcnbt.at(root,'/x/0').type=2
  assert.throws(()=>mcnbt.encode(root),{code:'invalid_nbt'})
})

test('SDK keeps exact references and incomplete role lookups distinct',async()=>{
  const tmp=mkdtempDisposableSync(join(tmpdir(),'sdk refs '))
  try{
    const pack=tmp.path
    mkdirSync(join(pack,'data/my/recipe'),{recursive:true})
    const path='data/my/recipe/any.json'
    writeFileSync(join(pack,path),'{"type":"other:form","odd":{"m:a":["m:b"]}}')
    const refs=await mcrg.search({pack,ref:['m:a','m:b'],type:'recipe'})
    assert.equal(refs.code,0)
    assert.equal(refs.scope,'json-references')
    assert.deepEqual(refs.rows.map(r=>[r.record.part,r.location]),[['key','/odd/m:a'],['value','/odd/m:a/0']])
    const roles=await mcrg.search({pack,input:'m:b',ids:true})
    assert.deepEqual(roles.rows,[])
    assert.equal(roles.scanComplete,true)
    assert.equal(roles.complete,false)
    assert.equal(roles.code,2)
    assert.equal(roles.unresolved,1)
    assert.deepEqual(roles.examples,[{path,id:'my:any',role:'input',ref:'m:b',location:'/odd/m:a/0',part:'value'}])
  }finally{tmp.remove()}
})
