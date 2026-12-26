import {mcbench} from 'mc-tools'
const host=await mcbench.connect()
try{
  const {query,dev}=host
  const id=process.argv[2]??'create:mixing'
  const schema=await query.kubejs.recipe({id})
  const method=await query.kubejs.members({of:'ServerEvents.recipes',id:'remove'})
  const code='ServerEvents.recipes(event => {\n  event.remove({ type: '+JSON.stringify(id)+' })\n})'
  const check=await dev.check({path:'kubejs/server_scripts/demo.js',content:code})
  console.log(JSON.stringify({schema,method,code,check}))
  if(check.status!=='passed')process.exitCode=check.errors?1:3
}finally{host.close()}
