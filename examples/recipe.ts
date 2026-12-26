import {mcenv,mcrg,mcbench} from 'mc-tools'
import type {Data} from 'mc-tools'

type RecipeReport={target:Data,id:string,files:Data[],complete:boolean,issues:string[],loaded?:Data[],loadedPartial?:boolean,loadedOutputs?:Data[]}

const id=process.argv[2]??'create:crushing/gravel'
const {target}=await mcenv.inspect()
const declarations=await mcrg.search({id,type:'recipe',field:['result','results/*']})
const files=declarations.rows.map(({path,location,record})=>{
  const obj=record&&typeof record==='object'&&!Array.isArray(record)?record:{}
  const item=typeof record==='string'?record:obj.item??obj.id??null
  return {path,location,item,chance:obj.chance??null,declared:record}
})
const report:RecipeReport={target,id,files,complete:declarations.complete,issues:declarations.issues}
if(process.env.MCBENCH_DIR){
  const host=await mcbench.connect()
  try{
    const loaded=await host.query.server.recipe({id,details:true})
    report.loaded=loaded.rows
    report.loadedPartial=loaded.partial
    report.loadedOutputs=loaded.rows[0]?.outputs
  }finally{host.close()}
}
console.log(JSON.stringify(report))
if(declarations.errors)process.exitCode=2
