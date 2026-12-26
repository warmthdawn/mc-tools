import {mcenv,mcrg,mcbench} from 'mc-tools'
import type {Data} from 'mc-tools'

const id=process.argv[2]??'create:crushing/gravel'
const {target}=await mcenv.inspect()
const found=await mcrg.search({id,type:'recipe',ref:'*',nested:true})
const files=new Map<string,Data[]>()
for(const {path,location,record} of found.rows){
  const {ref,part,role,count,amount,chance}=record
  const refs=files.get(path)??[]
  refs.push({location,ref,part,role,count,amount,chance:role==='output'?chance??null:chance})
  files.set(path,refs)
}
// A declaration can contain no explicit IDs. Keep the number of documents
// separate from the number with references and from runtime availability.
const report:Data={target,id,scope:found.scope,documents:found.documents,complete:found.complete,issues:found.issues,
  files:Array.from(files,([path,references])=>({path,references}))}
if(process.env.MCBENCH_DIR){
  const host=await mcbench.connect()
  try{
    const loaded=await host.query.server.recipe({id,details:true})
    report.loaded=loaded.rows
    report.loadedPartial=loaded.partial
  }finally{host.close()}
}
console.log(JSON.stringify(report))
if(!found.complete)process.exitCode=2
