import {spawnSync} from 'node:child_process'
import {readdirSync} from 'node:fs'
import {join} from 'node:path'
import {pythonExecutable} from '../src/common/python.mjs'
import {root} from '../src/java/runtime.mjs'

// The default suite uses only its own instances and sessions. Runtime mod tests require an explicit command.
const env={...process.env}
for(const key of ['MC_PACK','MCBENCH_DIR','CURSEFORGE_API_KEY','CCL_CURSEFORGE_API_KEY'])delete env[key]
function run(file,args){
  const child=spawnSync(file,args,{cwd:root,env,stdio:'inherit'})
  if(child.error)throw child.error
  if(child.status!==0)process.exit(child.status??1)
}
const files=readdirSync(join(root,'tests')).sort()
for(const name of files.filter(s=>s.endsWith('.py')))run(pythonExecutable(),['-EBs','tests/'+name])
run(process.execPath,['--test',...files.filter(s=>s.endsWith('.test.mjs')).map(name=>'tests/'+name)])
