import {join,delimiter} from 'node:path'
import {mkdtempDisposableSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {root,build,minecraftHome,execute,jdk} from '../src/java/runtime.mjs'
import {parse} from '../src/common/cli.mjs'
import {compileJava} from './host.mjs'

const {values:o}=parse(process.argv.slice(2),['mc-home'])
const temp=mkdtempDisposableSync(join(tmpdir(),'bench-device-'))
try{
  const home=minecraftHome(o)
  const platform=({darwin:'macos',linux:'linux',win32:'windows'})[process.platform]
  const arch=process.arch==='arm64'?'-arm64':''
  const libs=['lwjgl','lwjgl-glfw'].flatMap(lib=>{
    const base=join(home,'libraries/org/lwjgl',lib,'3.3.1',lib+'-3.3.1')
    return [base+'.jar',base+'-natives-'+platform+arch+'.jar']
  })
  const cp=[temp.path,join(build,'mcbench-device.jar'),...libs]
  compileJava([join(root,'host/test/InputSmoke.java')],cp,temp.path)
  const args=['-Djava.awt.headless=true','-Dmcbench.virtual=true','-Dmcbench.dir='+temp.path,
    '-javaagent:'+join(build,'mcbench-input.jar'),'-Xverify:all','-cp',cp.join(delimiter),'dev.mcbench.InputSmoke']
  console.log(execute(jdk(),args,{cwd:temp.path}))
}finally{temp.remove()}
