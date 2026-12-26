import {test} from 'node:test'
import assert from 'node:assert/strict'
import {mkdtempDisposableSync,writeFileSync,readFileSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {deflateSync} from 'node:zlib'
import {encode,binary} from '../src/nbt/codec.mjs'
import {parseText,stringify} from '../src/nbt/text.mjs'
import {readNBT} from '../src/nbt/main.mjs'

test('NBT round-trips modified UTF, typed arrays, 64-bit integers, negative zero, gzip and zlib',t=>{
  const tmp=mkdtempDisposableSync(join(tmpdir(),'nbt-'))
  t.after(()=>tmp.remove())
  const input='{n:"你好\0🎁",b:1b,s:2s,k:[B;0b,-1b],l:[L;9223372036854775807L],i:[I;3],f:-0f,d:1.5d,"a~/b":[{}]}'
  for(const compression of ['none','gzip','zlib']){
    const out=join(tmp.path,compression+'.nbt')
    const options={input,from:'snbt',to:'nbt',out,compression}
    readNBT('-',options)
    assert.throws(()=>readNBT('-',options),{code:'EEXIST'})
    assert.equal(readNBT(out).snbt,input)
    assert.equal(readNBT(out,{path:'/a~0~1b/0'}).snbt,'{}')
    const other=out+'-copy'
    readNBT(out,{to:'nbt',out:other})
    assert.deepEqual(readFileSync(other),readFileSync(out))
  }
  const doc=binary(encode({type:9,element:3,value:[]},'abc'))
  assert.equal(doc.name,'abc')
  assert.deepEqual(stringify(doc.root).warnings,['empty_list_element_type'])
})

test('MCA uses world chunk coordinates and separates absent, mismatched and corrupt records',t=>{
  const tmp=mkdtempDisposableSync(join(tmpdir(),'region-'))
  t.after(()=>tmp.remove())
  const path=join(tmp.path,'r.-1.0.mca')
  const region=Buffer.alloc(12288),data=deflateSync(encode(parseText('{sections:[{Y:-2b}]}').root))
  region.writeUInt32BE(513,4*(31+32*4))
  region.writeUInt32BE(data.length+1,8192)
  region[8196]=2
  data.copy(region,8197)
  writeFileSync(path,region)
  assert.equal(readNBT(path,{chunk:[-1,4],path:'/sections/0/Y'}).snbt,'-2b')
  assert.throws(()=>readNBT(path,{chunk:[1,4]}),{code:'wrong_region'})
  assert.throws(()=>readNBT(path,{chunk:[-1,5]}),{code:'chunk_not_saved'})
  assert.throws(()=>readNBT(path,{chunk:[-1,4],path:'/foo'}),{code:'missing_field'})
  region[8194]=255
  writeFileSync(path,region)
  assert.throws(()=>readNBT(path,{chunk:[-1,4]}),{code:'damaged_region'})
})
test('invalid list, integer and duplicate key are not rewritten',()=>{
  for(const input of ['[1,2b]','[B;1]','{n:256b}','{n:1,n:2}','[L;9223372036854775808L]'])
    assert.throws(()=>parseText(input),{code:'invalid_snbt'})
})

test('typed NBT differences preserve long values, list types, field escapes and limits',async()=>{
  const {mcnbt}=await import('mc-tools')
  const a=parseText('{"a/b~":1b,list:[L;9007199254740992L],a:{},remove:1}').root
  const b=parseText('{a:{},list:[L;9007199254740993L],"a/b~":1,add:2}').root
  const report=mcnbt.diff(a,b)
  assert.equal(report.changed,true)
  assert.deepEqual(report.rows.map(r=>r.path),['/a~1b~0','/list/0','/remove','/add'])
  assert.equal(report.rows[0].before.type,'byte')
  assert.equal(report.rows[1].after.snbt,'9007199254740993L')
  assert.equal(mcnbt.diff(a,b,{path:'/add'}).rows[0].before,null)
  assert.equal(mcnbt.diff(a,b,{limit:2}).truncated,true)
  assert.equal(mcnbt.diff(a,b,{limit:4}).truncated,false)
  assert.equal(mcnbt.diff(parseText('{k:2,y:3}').root,parseText('{y:3,k:2}').root).changed,false)
  assert.equal(mcnbt.diff({type:9,element:3,value:[]},{type:9,element:1,value:[]}).changed,true)
  assert.throws(()=>mcnbt.diff(a,b,{path:'/missing'}),{code:'missing_field'})
})
