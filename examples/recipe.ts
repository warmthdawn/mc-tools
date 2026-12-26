import {mcbench} from 'mc-tools'

// A recipe can be supplied entirely by running code. Never substitute a local
// file when the server is unavailable or the recipe is absent from its manager.
const [id='minecraft:stick',input]=process.argv.slice(2)
try{
  const host=await mcbench.connect()
  try{
    const {mode,directory,pid,minecraft}=await host.query.session()
    const page=await host.query.server.recipe({id,...(input?{input}:{}),details:true})
    console.log(JSON.stringify({target:{mode,directory,pid,minecraft},...page}))
    if(page.partial||page.nextCursor!=null)process.exitCode=3
    else if(!page.rows.length)process.exitCode=1
  }finally{host.close()}
}catch(error){
  const failure=error as Error & {code?:string}
  console.error(JSON.stringify({code:failure.code??'query_failed',message:failure.message}))
  process.exitCode=2
}
