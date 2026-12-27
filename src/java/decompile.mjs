import { randomBytes } from 'node:crypto'
import { mkdtempDisposableSync, readFileSync, existsSync, mkdirSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { resolve, join } from 'node:path'
import { compiler, dependency, execute, jdk, gameJar, gameTarget, mappings, minecraftHome } from './runtime.mjs'
import { readMember } from '../common/member.mjs'
import { fail, integer, parse } from '../common/cli.mjs'

const help=`mcdecomp JAR!/a/b/Class.class [--method 'name(I)V'] [--mapped] [--json]
mcdecomp JAR --class a.b.Class [--bytecode | --sources SOURCES.jar]
mcdecomp JAR --package a.b [--limit 20]

参数可直接接 mcjava 的 path，--method 也接受整个 caller 符号。
--mapped  用本机 Forge 1.20.1 或 NeoForge 1.21.1 对应映射转为 named 名称。可指定 --namespace srg|obf|named
--sources 指定源码归档。按确切路径读取，不自动判定来源或版本一致性
--bytecode  使用 javap 读取字节码。默认通过 Vineflower 反编译所选类及内部类
--package   只取该包第一层的类，默认至多 20 个外部类，硬上限 64
--pack DIR  解析相对路径，默认 MC_PACK 或当前目录。映射可另设 --mc-home 和 --mappings`

function methodCode(bytecode,selected) {
  if(!selected.length)return bytecode
  const blocks=bytecode.split(/(?=^  \S[^\n]*;\r?\n    descriptor: )/m)
  const matches=blocks.filter(block=>{
    const [,header,desc]=block.match(/^  (.*);\r?\n    descriptor: (\S+)/)||[]
    if(!desc)return false
    const name=header.split('(')[0].split(' ').at(-1)
    return selected.some(key=>key===name+desc || key==='<init>'+desc && name.includes('.') || key==='<clinit>'+desc && name==='{}')
  })
  if(!matches.length)fail('method_unavailable','javap 输出中未找到选定方法')
  return matches.join('\n').replace(/\n}\s*$/,'\n')
}

export function decompile(input, opts={}) {
  const home=minecraftHome(opts), pack=resolve(opts.pack||process.env.MC_PACK||'.')
  const parts=input.split('!/')
  const member=parts.length>1&&parts.at(-1).endsWith('.class')?parts.pop():null
  const location=parts.join('!/')
  if([member,opts.class,opts.package].filter(Boolean).length!==1)fail('usage','需要精确的类路径、--class 或 --package')
  if(opts.package&&(opts.method||opts.bytecode||opts.sources))fail('usage','--package 只支持反编译')
  if(opts.bytecode&&opts.sources)fail('usage','--bytecode 和 --sources 不能同时使用')
  if(opts.limit&&!opts.package)fail('usage','--limit 只用于 --package')
  const target=member?.slice(0,-6)??opts.class?.replaceAll('.','/')
  const pkg=opts.package?.replaceAll('.','/')
  const name=/^[\w$]+(?:\/[\w$]+)*$/
  if(!name.test(target??pkg))fail('invalid_class','需要精确类名或包名')
  let method=opts.method
  if(method?.includes('#')){
    const [owner,member]=method.split('#')
    if(owner.replaceAll('.','/')!==target)fail('owner_mismatch','caller 所属类与目标路径不一致')
    method=member
  }
  if(method&&!/^(?:[\w$]+|<init>|<clinit>)(?:\([^)]*\).*)?$/.test(method))fail('usage','无效的 --method')
  const run=compiler(home,['Names','Navigator','Slice','Extract'],['asm','commons','tree','gson'])
  if(opts.sources) {
    if(opts.mapped||opts.mappings||method?.includes('('))fail('usage','指定源码时仅支持方法名，不对源码推断 JVM 描述符')
    const source=opts.sources+'!/'+target.split('$')[0]+'.java'
    const text=readMember(source,pack).toString('utf8')
    const code=method?run('Extract',['name',method],{input:text}):text
    return {kind:'source',input,source,verified:false,files:[{name:source,code}]}
  }
  const auto=opts.mapped&&!opts.mappings&&!process.env.MC_MAPPINGS?gameTarget(pack):undefined
  const neo=auto?.loader==='neoforge'
  const namespace=opts.namespace??(neo?'named':'srg')
  if(!['srg','named','obf'].includes(namespace)||neo&&namespace==='srg')fail('usage','无效的 --namespace')
  const mapping=opts.mapped||opts.mappings||process.env.MC_MAPPINGS?mappings(opts,home,auto):null
  const client=auto&&!neo&&existsSync(gameJar(home))?gameJar(home):null
  const limit=integer(opts.limit??20,'--limit',1,64)
  const tmp=mkdtempDisposableSync(join(tmpdir(),'mcdecomp-'))
  try{
    let jar=resolve(pack,location)
    if(parts.length>1){
      jar=join(tmp.path,'inner.jar')
      writeFileSync(jar,readMember(location,pack))
    }
    const directory=join(tmp.path,'classes'), dest=join(tmp.path,'java')
    mkdirSync(directory)
    const marker=method&&!opts.bytecode?'Selection'+randomBytes(8).toString('hex'):null
    const request={jar, target, pkg, method, mapping, namespace, client, directory, limit, marker}
    const selection=JSON.parse(run('Slice',[],{input:JSON.stringify(request)}))
    const result={input,gameTarget:auto,kind:opts.bytecode?'bytecode':'decompiled',mapped:!!mapping,
      methods:selection.selected,files:[]}
    if(opts.bytecode){
      const bytes=join(directory,selection.target+'.class')
      const text=execute(jdk('javap'),['-p','-s','-c',bytes])
      result.files.push({name:selection.target+'.class',code:methodCode(text,selection.selected)})
    }else{
      mkdirSync(dest)
      const vf=dependency('vineflower',home)
      execute(jdk(),['-Xmx768m','-jar',vf,'--skip-extra-files=true','--thread-count=2',
        '--log-level=error','--folder',directory,dest])
      for(const cls of selection.outer){
        const name=cls+'.java', file=join(dest,name)
        if(!existsSync(file))fail('decompilation_failed','未生成 '+name+'，可改用 --bytecode')
        const content=readFileSync(file,'utf8')
        const code=marker?run('Extract',['annotation',marker],{input:content}):content
        result.files.push({name,code})
      }
    }
    return result
  }finally{tmp.remove()}
}

export function main(args){
  const {values:o,positionals}=parse(args,
    ['pack','mc-home','mappings','namespace','sources','class','package','limit','method'],['mapped','bytecode'])
  if(o.help){console.log(help);return}
  if(positionals.length!==1)fail('usage','指定一个 JAR 或归档内的类路径，参见 mcdecomp --help')
  const result=decompile(positionals[0],o)
  if(o.json)console.log(JSON.stringify({ok:true,...result}))
  else for(const file of result.files) {
    if(result.files.length>1)console.log('// '+file.name)
    process.stdout.write(file.code.trimEnd()+'\n')
  }
}
