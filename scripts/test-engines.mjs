import {join,delimiter,resolve} from 'node:path'
import {tmpdir} from 'node:os'
import {mkdtempDisposableSync,readdirSync} from 'node:fs'
import {minecraftHome,root,execute,jdk,build} from '../src/java/runtime.mjs'
import {libraries,compileJava} from './host.mjs'
import {parse} from '../src/common/cli.mjs'

const {values:options}=parse(process.argv.slice(2),['pack','mc-home','forge'])
const folder=resolve(options.pack||process.env.MC_PACK||'.','mods')
const mods=readdirSync(folder).filter(s=>/^(?:rhino-forge|kubejs-forge|CraftTweaker-forge)-.+\.jar$/i.test(s))
if(mods.length!==3)throw Error('需要 KubeJS、Rhino 和 CraftTweaker')
const tmp=mkdtempDisposableSync(join(tmpdir(),'mcbench-scripts-'))
try{
  const cp=[tmp.path,...['mcbench','mcbench-kubejs','mcbench-crt'].map(name=>join(build,name+'.jar')),
    ...mods.map(name=>join(folder,name)),...libraries(minecraftHome(options),options.forge).compile]
  compileJava([join(root,'host/test/ScriptSmoke.java')],cp,tmp.path)
  console.log(execute(jdk(),['-cp',cp.join(delimiter),'dev.mcbench.ScriptSmoke'],{cwd:tmp.path}))
}finally{tmp.remove()}
