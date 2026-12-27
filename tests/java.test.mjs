import {test} from 'node:test'
import assert from 'node:assert/strict'
import {writeFileSync, mkdirSync, copyFileSync} from 'node:fs'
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

test('NeoForge selects only matching named game classes and never silently borrows SRG',t=>{
  const {dir,jar}=classes(t)
  const writeProfile=v=>writeFileSync(join(dir,'.mcenv.json'),JSON.stringify({minecraftVersion:'1.21.1',dependencies:{neoforge:v}}))
  const lib=join(dir,'libraries/net/neoforged/neoforge/21.1.194')
  const file=join(lib,'neoforge-21.1.194-client.jar')
  const opts={pack:dir,game:true,'mc-home':dir}
  mkdirSync(lib,{recursive:true})
  copyFileSync(jar,file)
  writeProfile('21.1.194')
  assert.throws(()=>navigate('class','Demo',[],opts),{code:'game_jar_missing'})
  const form='1.21.1-20240808.144430'
  const game=join(dir,'libraries/net/minecraft/client',form)
  const base=join(game,'client-'+form+'-srg.jar')
  mkdirSync(game,{recursive:true})
  copyFileSync(jar,base)
  const universal=join(lib,'neoforge-21.1.194-universal.jar')
  function metadata(v){
    writeFileSync(join(dir,'metadata'),[
      'Manifest-Version: 1.0','','Name: neoform/','Specification-Title: Minecraft',
      'Implementation-Version: '+form,'','Name: forge/','Specification-Title: NeoForge',
      'Implementation-Version: '+v,'',''
    ].join('\n'))
    execute(jdk('jar'),['cfm',universal,'metadata','demo/Demo.java'],{cwd:dir})
  }
  metadata('21.1.195')
  assert.throws(()=>navigate('class','Demo',[],opts),{code:'game_jar_missing'})
  metadata('21.1.194')
  writeFileSync(join(dir,'demo/Demo.java'),'package demo; public class Demo { public int patched; }')
  execute(jdk('javac'),['--release','17','-proc:none','demo/Demo.java'],{cwd:dir})
  execute(jdk('jar'),['cf',file,'demo/Demo.class'],{cwd:dir})
  const result=navigate('class','Demo',[],opts)
  assert.equal(result.namespace,'named')
  assert.equal(result.scope.target.loaderVersion,'21.1.194')
  assert.deepEqual(result.rows.map(row=>row.path),[file+'!/demo/Demo.class'])
  assert.equal(navigate('members','Demo#patched',[],opts).rows.length,1)
  assert.equal(navigate('members','Demo#amount',[],opts).rows.length,0)
  assert.equal(navigate('class','demo.Count',[],opts).rows[0].path,base+'!/demo/Count.class')
  assert.equal(navigate('parents','Demo',[],opts).complete,true)
  assert.equal(navigate('callers','Demo#count(I)I',[],opts).rows.length,0)
  writeProfile('21.1.195')
  assert.throws(()=>navigate('class','Demo',[],opts),{code:'game_jar_missing'})
})

test('automatic game JAR and mapping checks reject a different instance before reading any game class',t=>{
  const {dir,jar}=classes(t)
  for(const deps of [{minecraft:'1.21',neoforge:'21.0.167'},{minecraft:'1.20.1','fabric-loader':'0.15.0'}]){
    writeFileSync(join(dir,'modrinth.index.json'),JSON.stringify({formatVersion:1,game:'minecraft',dependencies:deps,files:[]}))
    assert.throws(()=>navigate('class','Demo',[],{pack:dir,game:true}),{code:'game_target_mismatch'})
    assert.throws(()=>navigate('map','Demo',[],{pack:dir}),{code:'game_target_mismatch'})
    assert.equal(navigate('class','demo.Demo',[jar],{pack:dir}).rows.length,1)
  }
})
