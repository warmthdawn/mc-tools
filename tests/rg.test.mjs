import { test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempDisposableSync, mkdirSync, writeFileSync, symlinkSync, readFileSync, readdirSync } from 'node:fs'
import { dirname,join,resolve } from 'node:path'
import { tmpdir } from 'node:os'
import { crc32,deflateRawSync } from 'node:zlib'
import { spawnSync } from 'node:child_process'
import { parse,run } from '../src/rg/main.mjs'
const cli=resolve(import.meta.dirname,'../bin/mcrg')
// Tiny data-only ZIP fixtures, including names an extractor should never write.
function zip(entries,store=false) {
  const data=[],index=[]
  let n=0
  for(const [name,content] of Object.entries(entries)){
    const key=Buffer.from(name),raw=Buffer.from(content),body=store?raw:deflateRawSync(raw)
    const h=Buffer.alloc(30),c=Buffer.alloc(46)
    h.writeUInt32LE(0x04034b50)
    h.writeUInt16LE(20,4);h.writeUInt16LE(0x800,6);h.writeUInt16LE(store?0:8,8)
    h.writeUInt32LE(crc32(raw),14);h.writeUInt32LE(body.length,18)
    h.writeUInt32LE(raw.length,22);h.writeUInt16LE(key.length,26)
    c.writeUInt32LE(0x02014b50);c.writeUInt16LE(20,4)
    h.copy(c,6,4);c.writeUInt32LE(n,42)
    data.push(h,key,body);index.push(c,key)
    n+=h.length+key.length+body.length
  }
  const end=Buffer.alloc(22),directory=Buffer.concat(index)
  end.writeUInt32LE(0x06054b50);end.writeUInt16LE(index.length/2,8);end.writeUInt16LE(index.length/2,10)
  end.writeUInt32LE(directory.length,12);end.writeUInt32LE(n,16)
  return Buffer.concat([...data,directory,end])
}
async function invoke(args) {
  let out='',err=''
  const code=await run(args,{write:s=>out+=s,diagnose:s=>err+=s})
  return {code,out,err,lines:out.trimEnd().split('\n').filter(Boolean),json:()=>out.trim().split('\n').map(x=>JSON.parse(x))}
}
function pack(t) {
  const tmp=mkdtempDisposableSync(join(tmpdir(),'mc rg test-'))
  t.after(()=>tmp.remove())
  const root=tmp.path
  const put=(key,data)=>{
    const p=join(root,key)
    mkdirSync(dirname(p),{recursive:true})
    writeFileSync(p,data)
    return p
  }
  const query=(...args)=>invoke(['--pack',root,...args])
  return {put,root,query}
}
test('same line numbers as rg, with CRLF, UTF-8, last line without LF, repeated patterns and byte columns',async t=>{
  const {put,query}=pack(t)
  const file=put('a中文.js','Hello\n一二 Hello & hello\r\nanother\nHello1\nHELLO')
  const args=['-iw','-e','hello','-e','another']
  const native=spawnSync('rg',['--no-config','--json',...args,file],{encoding:'utf8'})
  assert.equal(native.status,0)
  const expected=native.stdout.trim().split('\n').map(JSON.parse).filter(x=>x.type==='match')
    .map(({data:d})=>[d.line_number,d.submatches[0].start+1,d.lines.text.replace(/\r?\n$/,'')])
  const result=await query(...args,'--json')
  assert.equal(result.code,0)
  assert.deepEqual(result.json().map(r=>[r.line,r.column,r.text]),expected)
  assert.deepEqual((await query('-io','hello')).lines.map(s=>s.split(':')[1]),['1','2','2','4','5'])
  assert.deepEqual((await query('-vx','Hello')).lines.map(s=>s.split(':')[1]),['2','3','4','5'])
  assert.equal((await query('-NIF','Hello1')).out,'Hello1\n')
  assert.equal((await query('-F','-e','[')).code,1)
})
test('context and file limits reset inside archives, paths round-trip to --cat, file listing supports NUL',async t=>{
  const {query,put}=pack(t)
  const path='mods/a b.jar'
  put(path,zip({'a.txt':'no\nhit\nlast','dir/b.md':'hit\nhit\nend\n','x.png':Buffer.from([0,1,2])}))
  const r=await query('-C1','hit','--json')
  assert.deepEqual(r.json().map(x=>[x.path,x.kind,x.line]),[
    [path+'!/a.txt','context',1],[path+'!/a.txt','match',2],[path+'!/a.txt','context',3],
    [path+'!/dir/b.md','match',1],[path+'!/dir/b.md','match',2],[path+'!/dir/b.md','context',3]])
  assert.equal((await query('-cm1','hit')).out,path+'!/a.txt:1\n'+path+'!/dir/b.md:1\n')
  assert.equal((await query('-l0','hit')).out,path+'!/a.txt\0'+path+'!/dir/b.md\0')
  assert.equal((await query('--limit','1','hit')).lines.length,1)
  assert.equal((await query('--files','-0','-g','*.md')).out,path+'!/dir/b.md\0')
  assert.equal((await query('--cat',r.json()[1].path)).out,'no\nhit\nlast')
  assert.equal((await query('--cat',path+'!/missing.txt')).code,2)
  await assert.rejects(query('--cat',path),/文件路径/)
  assert.equal((await query('-q','hit')).out,'')
  assert.equal((await query('-q','not found')).code,1)
})
test('JAR, ZIP data pack and nested mod, matching outer or inner paths without extraction',async t=>{
  const {query,put,root}=pack(t)
  put('mods/demo.jar',zip({'assets/demo/lang/zh_cn.json':'{"item.demo.gear":"齿轮"}',
    'META-INF/jarjar/inner.jar':zip({'fabric.mod.json':'{"id":"gear"}'},true)}))
  put('datapacks/a.zip',zip({'data/demo/loot_table/blocks/测试.json':'{"gear":1}'}))
  const inner='mods/demo.jar!/META-INF/jarjar/inner.jar!/fabric.mod.json'
  assert.equal((await query('-t','manifest','gear')).code,1)
  assert.equal((await query('--nested','-l','-t','manifest','gear')).out,inner+'\n')
  assert.equal((await query('--cat',inner)).out,'{"id":"gear"}')
  assert.equal((await query('-g','demo*.jar','gear')).lines.length,1)
  assert.equal((await query('-g','*.json','-g','!*.jar','gear')).lines.length,1)
  assert.equal((await query('-g','assets/**','齿轮')).lines.length,1)
  assert.equal((await query('-t','loot','gear')).lines.length,1)
  assert.equal((await query('-t','lang','齿轮')).lines.length,1)
  assert.deepEqual(readdirSync(root).sort(),['datapacks','mods'])
})
test('arbitrary JSON fields, wildcards, JSON Pointer escaping, JSONL and array indices',async t=>{
  const {query,put}=pack(t)
  put('data/demo/loot_tables/chests/a.json',JSON.stringify({pools:[{conditions:[{condition:'forge:enabled'}]}],'a/b':{'~name':'ok'}}))
  put('data/demo/custom/weird.jsonl','{"amount":1}\n{"amount":2}\n')
  const hit=await query('-t','loot','--field','**/condition','enabled','--json')
  assert.equal(hit.json()[0].location,'/pools/0/conditions/0/condition')
  assert.equal(hit.json()[0].record,'forge:enabled')
  assert.equal((await query('--field','pools/*/conditions/*/condition','^forge:')).lines.length,1)
  assert.equal((await query('--field','/a~1b/~0name','^ok$')).lines.length,1)
  assert.equal((await query('--field','/amount','^2$','--json')).json()[0].location,'L2/amount')
  assert.equal((await query('--field','/amount','^2$','--json')).json()[0].record,2)
  const multi=await query('--field','**/condition','--field','/a~1b/*','--field','**/condition','--field','**/~0name','--json')
  assert.deepEqual(multi.json().map(row=>row.location),['/pools/0/conditions/0/condition','/a~1b/~0name'])
  put('bad.json','not JSON')
  assert.equal((await query('--field','**/condition','enabled')).code,2)
})
test('slot filters keep singular and plural folders, exact IDs, chance and duplicate origins',async t=>{
  const {query,put}=pack(t)
  const r={type:'mod:crush',ingredients:[{item:'m:rock'}],results:[{item:'m:stone'},{id:'m:dust',chance:0.125}]}
  put('data/m/recipe/raw.json',JSON.stringify(r))
  put('mods/x.jar',zip({'data/m/recipes/raw.json':JSON.stringify(r)}))
  put('kubejs/server_scripts/recipe.js',"event.remove({output:'m:dust'})")
  const args=['--recipe-type','mod:crush','--input','m:rock','--output','m:dust','--json']
  const rows=(await query(...args)).json()
  assert.equal(rows.length,2)
  assert.equal(rows[0].record.id,'m:raw')
  assert.equal(rows[0].record.matches[1].value.chance,0.125)
  assert.equal((await query(...args,'data/m/recipe')).json().length,1)
  assert.equal((await query('--output','m:du')).code,1)
  assert.equal((await query('--input','m:dust')).code,1)
  assert.equal((await query('--output','m:dust','-g','*.js')).code,1)
})
test('does not execute scripts, follow symlinks or implicitly scan worlds, logs or hidden files',async t=>{
  const {put,query,root}=pack(t)
  const text='throw Error("needle")'
  const source=put('scripts/a.js',text)
  for(const name of ['saves/w/data/test.js','logs/latest.log','.cache/demo.js','backups/a.js','usercache.json'])put(name,text)
  symlinkSync(source,join(root,'link.js'))
  assert.deepEqual((await query('-l','needle')).lines,['scripts/a.js'])
  assert.deepEqual((await query('-l','needle','logs')).lines,['logs/latest.log'])
  assert.deepEqual((await query('-l','--hidden','needle')).lines,['.cache/demo.js','scripts/a.js'])
  assert.equal(readFileSync(source,'utf8'),text)
})
test('partial errors are distinct from absence, unread or invalid members are not silently served',async t=>{
  const {put,query}=pack(t)
  const good=zip({'data/a.json':'"needle"'},true)
  const bad=Buffer.from(good)
  bad[30+'data/a.json'.length]^=1
  put('bad.jar',bad)
  put('invalid.zip','bad ZIP')
  put('unsafe.jar',zip({'../escape.js':'needle'}))
  put('a.js','needle')
  assert.equal((await query('--files','bad.jar')).code,0)
  const r=await query('needle')
  assert.equal(r.code,2)
  assert.deepEqual(r.lines,['a.js:1:needle'])
  assert.match(r.err,/CRC mismatch/)
  assert.match(r.err,/unaddressable/)
  assert.match(r.err,/missing central directory/)
})

test('optional bytecode constants use constant indices, never pretending to be source lines',async t=>{
  const {put,query}=pack(t)
  const b=Buffer.from('cafebabe0000003d000301000446696e64010004e4b88061','hex')
  put('demo.jar',zip({'a/Example.class':b}))
  assert.equal((await query('Find')).code,1)
  assert.equal((await query('--files','-t','class')).out,'demo.jar!/a/Example.class\n')
  const row=(await query('-t','class','^一a$','--json')).json()[0]
  assert.deepEqual([row.line,row.location,row.source],[null,'cp[2]','class'])
  assert.equal((await query('-t','class','^Find$')).lines.length,1)
  await assert.rejects(query('--java','demo.jar'),/--java/)
  await assert.rejects(query('--java','demo.jar!/a/Example.class','two.jar'),/--java/)
})
test('executable reads stdin explicitly, preserves exit codes, pipeline-friendly JSON and invalid options',()=>{
  const call=(args,input='foo\nbar\nfoo')=>spawnSync(process.execPath,[cli,...args],{input,encoding:'utf8',timeout:10000})
  const result=call(['--json','foo','-'])
  assert.equal(result.status,0)
  assert.deepEqual(result.stdout.trim().split('\n').map(line=>JSON.parse(line).line),[1,3])
  assert.equal(call(['x','-']).status,1)
  assert.equal(call(['--','-dash','-'],'-dash').status,0)
  for(const args of [['--bogus'],['[','-'],['--input','bad'],['--viewer','jei','x'],['--limit','0','x'],
    ['--live','item','--input','m:x'],['--live','recipe','--viewer','jei'],['--cat','a','b']]) {
    const r=call(args)
    assert.equal(r.status,2,args)
    assert.equal(r.stdout,'')
  }
})
test('ID lookup reads only filenames, distinguishes tag registries and keeps duplicate sources',async t=>{
  const {query,put}=pack(t)
  put('data/mod/recipe/part/item.json','{"result":{"id":"mod:other"}}')
  put('mods/test.jar',zip({
    'data/mod/recipes/part/item.json':'invalid JSON is still a file',
    'data/mod/tags/items/part/item.json':'{}',
    'data/mod/tags/blocks/part/item.json':'{}',
    'data/mod/tags/worldgen/biome/cold.json':'{}',
    'data/mod/worldgen/biome/cold.json':'{}',
    'data/mod/recipe/x/part/item.json':'{}',
    'data/other/recipe/part/item.json':'{}'}))
  const r=await query('--id','mod:part/item','-t','recipe','--stats')
  assert.equal(r.lines.length,2)
  assert.equal(JSON.parse(r.err).bytes,0)
  assert.equal((await query('--id','#mod:part/item')).lines.length,2)
  assert.equal((await query('--id','mod:cold')).lines.length,2)
  assert.equal((await query('--id','#mod:cold','--json')).json()[0].resource.domain,'tags/worldgen/biome')
  assert.equal((await query('-F','mod:part/item')).code,1)
  const restricted=await query('--id','mod:part/item','-t','recipe','-e','other','--stats')
  assert.equal(restricted.lines.length,1)
  assert.equal(JSON.parse(restricted.err).documents,2)
  assert.equal((await query('--id','mod:part/item','--output','mod:other','data')).lines.length,1)
  assert.equal((await query('--files','-g','*.jar')).out,'mods/test.jar\n')
  await assert.rejects(query('--id','part/item'),/namespace/)
  await assert.rejects(query('--id','mod:part/item','-e','call','--symbol','ItemStack#getCount'),/--symbol/)
})
test('arbitrary pack formats, language aliases and binary file handling',async t=>{
  const {query,put}=pack(t)
  put('unknown.vendorformat','foo')
  put('x/READ','foo')
  put('mods/x.jar',zip({'config/sample.foo':'foo','assets/custom/opaque':Buffer.from([0,102,111,111])}))
  assert.equal((await query('-l','foo')).lines.length,3)
  assert.equal((await query('-t','config','foo')).lines.length,1)
  assert.equal((await query('-g','!*.jar','foo')).lines.length,2)
  assert.equal((await query('--files','-g','*.vendorformat')).out,'unknown.vendorformat\n')
})
test('a verifier can pipe JSON or JSONL to the same field reader',()=>{
  const call=input=>spawnSync(process.execPath,[cli,'--field','**/id','-'],{input,encoding:'utf8'})
  assert.equal(call('{"output":[{"id":"x:demo"}]}').stdout,'<stdin>#/output/0/id:x:demo\n')
  assert.equal(call('{"id":"x:first"}\n{"id":"x:second"}\n').stdout,'<stdin>#L1/id:x:first\n<stdin>#L2/id:x:second\n')
  assert.equal(call('null\n{"id":"x:second"}\n\n42\n').stdout,'<stdin>#L2/id:x:second\n')
  assert.equal(call('{\n "id":"x:pretty"\n}').stdout,'<stdin>#/id:x:pretty\n')
  const partial=call('{"id":"x:good"}\ninvalid\n{"id":"x:third"}\n')
  assert.equal(partial.status,2)
  assert.equal(partial.stdout,'<stdin>#L1/id:x:good\n<stdin>#L3/id:x:third\n')
})
test('asset IDs retain the item or block prefix, full file IDs include custom domains',async t=>{
  const {put,query}=pack(t)
  put('mods/x.jar',zip({
    'assets/x/models/item/part.json':'{"textures":{"all":"x:item/part"}}','assets/x/models/block/part.json':'{}',
    'assets/x/textures/item/part.png':Buffer.from([0,1]),
    'assets/x/textures/item/part.png.mcmeta':'{}','assets/x/blockstates/part.json':'{}',
    'assets/x/docs/part.md':'example', 'data/x/my_mod/part.csv':'a,b',
    'data/x/recipe/item/part.json':'{}'
  }))
  const rows=await query('--id','x:item/part','-t','asset','--json','--stats')
  assert.deepEqual(rows.json().map(r=>r.resource.fileId),['x:models/item/part.json','x:textures/item/part.png'])
  assert.equal(JSON.parse(rows.err).bytes,0)
  const field=await query('--id','x:item/part','--field','textures/*','--stats')
  assert.equal(field.out,'mods/x.jar!/assets/x/models/item/part.json#/textures/all:x:item/part\n')
  assert.equal(JSON.parse(field.err).documents,2) // recipe and model share this exact ID
  const onlyModel=await query('--id','x:item/part','-t','model','--field','textures/*','--stats')
  assert.equal(onlyModel.out,field.out)
  assert.equal(JSON.parse(onlyModel.err).documents,1)
  assert.equal((await query('--id','x:item/part','-t','data')).lines.length,1)
  assert.equal((await query('--id','x:part','-t','model')).code,1)
  assert.equal((await query('--id','x:part','-t','blockstate')).lines.length,1)
  assert.equal((await query('--id','x:docs/part.md')).out,'mods/x.jar!/assets/x/docs/part.md\n')
  assert.equal((await query('--id','x:my_mod/part.csv')).out,'mods/x.jar!/data/x/my_mod/part.csv\n')
  assert.equal((await query('--files','-t','texture')).lines.length,2)
  assert.equal((await query('--id','#x:item/part')).code,1)
})

test('pattern files, ordered iglobs and exclusions, per-document zeros and non-matches',async t=>{
  const {query,put}=pack(t)
  const rules=put('rules.txt','alpha\nbeta\n')
  put('mods/data.jar',zip({'A.JS':'alpha alpha\n beta','skip.js':'alpha','empty.js':'','deep/b.js':'gamma'}))
  const opts=['-f',rules,'--iglob','*.js','-G','skip*']
  const counts=await query(...opts,'--count-matches','--include-zero','--json')
  assert.deepEqual(counts.json().map(x=>x.count),[3,0,0])
  assert.equal((await query(...opts,'-c')).out,'mods/data.jar!/A.JS:2\n')
  assert.deepEqual((await query(...opts,'--files-without-match')).lines,['mods/data.jar!/empty.js','mods/data.jar!/deep/b.js'])
  assert.deepEqual((await query(...opts,'--files-without-match','--max-filesize','0')).lines,['mods/data.jar!/empty.js'])
  assert.deepEqual((await query('-d1','--files','--iglob','*.js','mods')).lines,['mods/data.jar!/A.JS','mods/data.jar!/skip.js','mods/data.jar!/empty.js'])
  assert.equal((await query('-b','--trim','beta','mods')).out,'mods/data.jar!/A.JS:2:12:beta\n')
})

test('multiline search and anchors never match across files or JAR entries',async t=>{
  const {query,put}=pack(t)
  put('x.jar',zip({'a.js':'begin\nmid\nend','b.js':'next file','c.js':'begin\nend\n'}))
  assert.equal((await query('-U','end\\nnext')).code,1)
  const result=await query('--multiline-dotall','--json','-o','begin.*end')
  assert.deepEqual(result.json().map(x=>[x.line,x.endLine,x.text]),[[1,3,'begin\nmid\nend'],[1,2,'begin\nend']])
  assert.equal((await query('-U','\\Anext file\\z','-l')).out,'x.jar!/b.js\n')
  const context=await query('-U','--json','-B1','mid\\nend')
  assert.deepEqual(context.json().map(x=>[x.kind,x.line]),[['context',1],['match',2]])
  await assert.rejects(query('-U','--field','foo','two'),/原始文本/)
})

test('compact resource IDs keep duplicate sources and distinguish nested built-in datapacks',async t=>{
  const {query,put}=pack(t)
  const recipe=JSON.stringify({type:'m:grind',ingredient:{item:'m:rock'}})
  put('demo.jar',zip({'data/x/datapacks/test/data/m/recipe/dust.json':recipe,'data/m/recipes/dust.json':recipe,
    'data/m/tags/items/rock.json':'{}'}))
  const ids=await query('--input','m:rock','--ids')
  assert.deepEqual(ids.lines,['m:dust','m:dust'])
  assert.equal((await query('--group-by','type')).out,'m:grind\t2\n')
  assert.equal((await query('--files','--group-by','namespace','-t','data')).out,'m\t3\n')
  assert.equal((await query('--ids','-t','tag')).out,'#m:rock\n')
  assert.equal((await query('--group-by','archive','--input','m:rock','--limit','1','--json')).json()[0].complete,false)
})

test('explicit pack traversal respects its own ignore file, independent of ancestor ignore rules',async t=>{
  const {put,root}=pack(t)
  put('.ignore','ignored/\n')
  put('ignored/.ignore','skip.js\n')
  put('ignored/skip.js','no')
  put('ignored/ok.js','yes')
  const result=await invoke(['--pack',join(root,'ignored'),'--files','-t','js'])
  assert.deepEqual(result.lines,['ok.js'])
})

test('reference discovery survives unknown serializers, arbitrary keys, renamed fields and changed nesting',async t=>{
  const {query,put}=pack(t)
  const target='odd:ore/red'
  const doc={type:'novel:unregistered','~/branch':[{[target]:[target,{z:target}]}],
    noise:[target+'_dust','prefix '+target,'#'+target]}
  const json=JSON.stringify(doc).replaceAll('odd:',String.raw`odd\u003a`)
  put('mods/x.jar',zip({'data/example/recipe/one.json':json,'odd/custom.json':json}))
  put('data/example/recipes/two.json',JSON.stringify({type:'changed:again',q:[[[[target]]]]}))
  const all=await query('--ref',target,'--json','--stats')
  assert.equal(all.code,0)
  assert.equal(JSON.parse(all.err).complete,true)
  const raw=all.json()
  assert.equal(raw.length,7)
  assert.deepEqual(raw.filter(r=>r.record.id==='example:one').map(r=>[r.location,r.record.part,r.record.role]),[
    ['/~0~1branch/0/odd:ore~1red','key','unknown'],
    ['/~0~1branch/0/odd:ore~1red/0','value','unknown'],
    ['/~0~1branch/0/odd:ore~1red/1/z','value','unknown']])
  assert.ok(raw.some(r=>r.location==='/q/0/0/0/0'))
  assert.deepEqual((await query('--ref',target,'-t','recipe','--ids')).lines,['example:two','example:one'])
  const filtered=await query('--input',target,'--ids','--stats')
  assert.equal(filtered.out,'')
  assert.equal(filtered.code,2)
  const stats=JSON.parse(filtered.err)
  assert.equal(stats.scanComplete,true)
  assert.equal(stats.complete,false)
  assert.equal(stats.unresolved,2)
  assert.equal(stats.errors,0)
  assert.equal(stats.examples[0].location,'/q/0/0/0/0')
  assert.match((await query('--output',target)).err,/--ref odd:ore\/red/)
  assert.equal((await query('--input',target,'--output','absent:id')).code,1)
  assert.equal((await query('--input',target,'--recipe-type','another:type')).code,1)
})

test('direct declarations, unknown uses and opposite roles remain disjoint in compact results',async t=>{
  const {query,put}=pack(t)
  const recipe=(file,data)=>put('data/m/recipes/'+file+'.json',JSON.stringify({type:'m:custom',...data}))
  recipe('direct',{ingredient:{item:'m:a'},result:'m:b'})
  recipe('opposite',{ingredient:{item:'m:b'},result:'m:a'})
  recipe('mixed',{ingredients:[{item:'m:a'}],layers:[{other:'m:a'}],result:'m:b'})
  for(let i=0;i<6;i++)recipe('unknown'+i,{w:[{item:'m:a'}],result:'m:b'})
  const args=['--input','m:a','--output','m:b','--stats']
  const ids=await query(...args,'--ids')
  assert.equal(ids.code,2)
  assert.deepEqual(ids.lines,['m:direct','m:mixed'])
  assert.equal(JSON.parse(ids.err).unresolved,7)
  assert.equal(JSON.parse(ids.err).examples.length,3)
  const grouped=await query(...args,'--group-by','type','--json')
  assert.deepEqual(grouped.json(),[{kind:'group',by:'type',key:'m:custom',count:2,complete:false}])
  const refs=await query('--ref','m:a','--recipe-type','m:custom','--json','--stats')
  assert.equal(refs.code,0)
  assert.equal(refs.json().length,10)
  assert.equal(refs.json().filter(r=>r.record.role==='unknown').length,7)
  assert.equal(JSON.parse(refs.err).complete,true)
  assert.equal((await query('--ref','m:a','--ref','m:b','--group-by','type')).out,'m:custom\t9\n')
  assert.equal((await query('--ref','m:a','--id','m:opposite','--json')).json()[0].record.role,'output')
})

test('smithing slots, tags and unrecognized wrappers expose the original reference location',async t=>{
  const {query,put}=pack(t)
  const file='data/m/recipes/path/data/inner/test.json'
  put(file,JSON.stringify({type:'minecraft:smithing_transform',base:{tag:'m:base'},
    template:'m:template',addition:{item:'m:addition'},result:{item:'m:result'}}))
  for(const [input,loc] of [['#m:base','/base/tag'],['m:template','/template'],['m:addition','/addition/item']]){
    const res=await query('--input',input,'--output','m:result','--json','--stats')
    assert.equal(res.code,0)
    assert.equal(res.json()[0].record.matches[0].location,loc)
    assert.equal(JSON.parse(res.err).unresolved,0)
  }
  assert.equal((await query('--input','m:base')).code,1)
  assert.equal((await query('--input','m:result')).code,1)
  assert.equal((await query('--input','m:addition','--ids')).out,'m:path/data/inner/test\n')
  assert.equal((await query('--ref','m:addition','--id','m:path/data/inner/test','--json')).json()[0].location,'/addition/item')
  put('data/m/recipes/other.json','{"type":"unknown:x","base":{"item":"m:addition"}}')
  const stats=JSON.parse((await query('--input','m:addition','--stats')).err)
  assert.equal(stats.matches,1)
  assert.equal(stats.unresolved,1)
  assert.equal(stats.examples[0].id,'m:other')
})

test('reference scans report invalid JSON, duplicate keys, non-UTF-8 and truncation independently',async t=>{
  const {query,put}=pack(t)
  put('data/m/recipe/duplicate.json','{"x":"m:lost","x":"m:kept"}')
  put('data/m/recipe/bad.json','{"broken":')
  put('data/m/recipe/utf.json',Buffer.from([0xff,0xee]))
  put('extra.jsonl','{"z":"m:lost"}\n{"y":"m:kept"}')
  const r=await query('--ref','m:lost','--ref','m:kept','--json','--stats')
  const stats=JSON.parse(r.err.trim().split('\n').at(-1))
  assert.equal(r.code,2)
  assert.equal(stats.scanComplete,false)
  assert.equal(stats.complete,false)
  assert.equal(stats.errors,3)
  assert.deepEqual(r.json().map(hit=>[hit.location,hit.record.ref]),
    [['/x','m:lost'],['/x','m:kept'],['L1/z','m:lost'],['L2/y','m:kept']])
  const limited=await query('--ref','m:lost','--limit','1','--stats','extra.jsonl')
  assert.equal(JSON.parse(limited.err).scanComplete,false)
  await assert.rejects(query('--ref','no-namespace'),/namespace/)
  await assert.rejects(query('--ref','m:a','--field','x'),/--ref/)
  await assert.rejects(query('--ref','m:a','--input','m:b'),/--ref/)
})

test('reference counts are per occurrence, and grouping uses each selected document once',async t=>{
  const {query,put}=pack(t)
  put('a.json','{"x":"m:a","y":"m:a"}')
  put('b.json','{"x":"other:b"}')
  assert.equal((await query('--ref','m:a','--count-matches','--include-zero')).out,'a.json:2\nb.json:0\n')
  assert.equal((await query('--ref','m:a','-x','-o')).lines.length,2)
  assert.equal((await query('--ref','m:a','--files-without-match')).out,'b.json\n')
  assert.equal((await query('--ref','m:a','-e','value','-c')).out,'a.json:2\n')
  assert.equal((await query('--ref','m:a','-e','key')).code,1)
})

test('declared nested scope and root boundaries cannot turn unvisited content into a clean miss',async t=>{
  const {query,put,root}=pack(t)
  const inner=zip({'data/d/recipe/x.json':'{"foreign":["m:a"]}'})
  const wrap=body=>zip({'m.jar':body})
  put('one.jar',wrap(wrap(wrap(inner))))
  put('two.jar',wrap(wrap(wrap(wrap(inner)))))
  const r=await query('--ref','m:a','--nested','--ids','--stats')
  const stats=JSON.parse(r.err.trim().split('\n').at(-1))
  assert.equal(r.out,'d:x\n')
  assert.equal(stats.complete,false)
  assert.equal(stats.nested,1)
  assert.equal(r.code,2)
  put('data/ancestor/recipes/workspace/data/m/recipe/own.json','{"result":"m:a"}')
  const local=await invoke(['--pack',join(root,'data/ancestor/recipes/workspace'),'--ref','m:a','--ids'])
  assert.equal(local.out,'m:own\n')
})

test('a single document can expose all explicit IDs without choosing fields, preserving zero chance',async t=>{
  const {query,put}=pack(t)
  put('data/demo/recipes/new.json',JSON.stringify({type:'abc:machine',mystery:[{['raw:piece']:'#group:parts'}],
    ingredient:{item:'abc:input'},result:{id:'abc:output',count:2,chance:0},noise:['ordinary text','1x abc:output']}))
  put('data/demo/recipes/empty.json','{"type":"abc:other"}')
  const found=await query('--id','demo:new','--ref','*','-t','recipe','--json')
  const entries=found.json().map(r=>r.record)
  assert.deepEqual(entries.map(r=>r.ref),['abc:machine','raw:piece','#group:parts','abc:input','abc:output'])
  assert.deepEqual(entries.map(r=>r.role),['type','unknown','unknown','input','output'])
  assert.equal(entries.at(-1).count,2)
  assert.equal(entries.at(-1).chance,0)
  assert.deepEqual((await query('--input','abc:input','--files-without-match')).lines,['data/demo/recipes/empty.json'])
  await assert.rejects(query('--input','*'),/namespace/)
})
