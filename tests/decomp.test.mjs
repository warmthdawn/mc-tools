import {test} from 'node:test'
import assert from 'node:assert/strict'
import {join} from 'node:path'
import {execute,jdk} from '../src/java/runtime.mjs'
import {navigate} from '../src/java/main.mjs'
import {decompile} from '../src/java/decompile.mjs'
import {classes} from './java-fixture.mjs'

test('mcdecomp isolates the selected overload, bytecode, sources and bounded package',t=>{
  const {jar,source,path,dir}=classes(t)
  const selected=decompile(path,{method:'demo.Demo#count(I)I'})
  assert.match(selected.files[0].code,/count\(int /)
  assert.doesNotMatch(selected.files[0].code,/Selection|count\(\)/)
  const dis=decompile(jar,{class:'demo.Demo',method:'count()I',bytecode:true})
  assert.match(dis.files[0].code,/count\(\);/)
  assert.doesNotMatch(dis.files[0].code,/count\(int\)/)
  const outer=join(dir,'outer.jar')
  execute(jdk('jar'),['cf',outer,'sample.jar'],{cwd:dir})
  const nested=navigate('class','demo.Demo',[outer],{nested:true})
  const fromSearch=decompile(nested.rows[0].path,{method:'count()I',bytecode:true})
  assert.match(fromSearch.files[0].code,/count\(\);/)
  const attached=decompile(path,{sources:source})
  assert.match(attached.files[0].code,/return amount \* factor;/)
  assert.equal(attached.verified,false)
  assert.throws(()=>decompile(jar,{package:'demo',limit:1}),/outer classes/)
  assert.equal(decompile(jar,{package:'demo'}).files.length,2)
})
