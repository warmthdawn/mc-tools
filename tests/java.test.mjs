import {test} from 'node:test'
import assert from 'node:assert/strict'
import {writeFileSync} from 'node:fs'
import {join} from 'node:path'
import {execute,jdk} from '../src/java/runtime.mjs'
import {navigate} from '../src/java/main.mjs'
import {classes} from './java-fixture.mjs'

test('mcjava distinguishes overloads, field accesses, handles, annotations and hierarchy',t=>{
  const {jar,dir}=classes(t)
  const run=(op,q,o)=>navigate(op,q,[jar],o).rows
  assert.equal(run('members','Demo#count').length,2)
  assert.equal(run('members','Demo#count(I)I')[0].descriptor,'(I)I')
  assert.deepEqual(run('callers','Demo#count(I)I').map(x=>x.caller),['demo.Demo#use(Ldemo/Demo;)I'])
  assert.deepEqual(run('callers','Demo#count()I').map(x=>x.kind).sort(),['invoke','methodHandle'])
  assert.deepEqual(run('refs','Demo#amount:I').map(x=>x.kind).sort(),['read','read','write'])
  assert.equal(run('annotations','demo.Demo#count')[0].annotation.descriptor,'Ljava/lang/Deprecated;')
  assert.equal(run('overrides','demo.Demo#count')[0].owner,'demo/Demo$Sub')
  assert.deepEqual(run('children','demo.Count').map(x=>x.direct),[true,false])
  assert.deepEqual(run('parents','demo.Demo$Sub').map(x=>x.owner),['demo/Demo','java/lang/Object','demo/Count'])
  const bad=join(dir,'corrupt.jar')
  writeFileSync(bad,'bad')
  const result=navigate('class','Demo',[bad,jar])
  assert.equal(result.rows.length,1)
  assert.equal(result.complete,false)
  assert.equal(result.errors,1)
})

test('embedded JARs report skipped coverage, stable paths and nullable final offsets',t=>{
  const {dir}=classes(t)
  const outer=join(dir,'outer.jar')
  execute(jdk('jar'),['cf',outer,'sample.jar'],{cwd:dir})
  const top=navigate('class','demo.Demo',[outer])
  assert.equal(top.complete,false)
  assert.equal(top.skippedNested,1)
  const all=navigate('class','demo.Demo',[outer],{nested:true,mixins:true})
  assert.equal(all.complete,true)
  assert.equal(all.nestedRead,1)
  assert.equal(all.nextOffset,null)
  assert.equal(all.rows[0].path,outer+'!/sample.jar!/demo/Demo.class')
  assert.deepEqual(all.rows[0].mixedBy,[])
})
