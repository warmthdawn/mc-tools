import {mcget,mcrg,mcbench} from 'mc-tools'
import type {Data} from 'mc-tools'

type RecipeReport={target:Data,id:string,files:Data[],complete:boolean,issues:string[],loaded?:Data[],loadedPartial?:boolean,loadedOutputs?:Data[]}

const id=process.argv[2]??'create:crushing/gravel'
const {target}=await mcget.inspect({offline:true})
const declarations=await mcrg.search({id,field:'results/*'})
const files=declarations.rows.map(({path,location,record})=>({
  path,location,item:record?.item??null,chance:record?.chance??null,declared:record
}))
const report:RecipeReport={target,id,files,complete:declarations.complete,issues:declarations.issues}
if(process.env.MCBENCH_DIR){
  const host=await mcbench.connect()
  try{
    const loaded=await host.query.server.recipe({id,details:true})
    report.loaded=loaded.rows
    report.loadedPartial=loaded.partial
    const detail=loaded.rows[0]?.create
    if(detail&&'items' in detail)report.loadedOutputs=detail.items
  }finally{host.close()}
}
console.log(JSON.stringify(report))
if(declarations.errors)process.exitCode=2
