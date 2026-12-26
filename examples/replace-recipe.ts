import {mcbench,mcdev,mcrg} from 'mc-tools'

// Preview only. No file writes and no script execution.
const id='create:crushing/gravel'
const item='minecraft:flint'
const desired=Number(process.argv[2]??0.2)
if(!Number.isFinite(desired)||desired<0||desired>1)throw Error('概率需要在 0 到 1 之间')
const host=process.env.MCBENCH_DIR?await mcbench.connect():undefined
try{
  const page=await host?.query.server.recipe({id,details:true})
  const live=page?.rows[0]
  if(host&&(!live||page?.partial||live.outputCoverage?.items!=='reader'))
    throw Error('当前会话无法确认这条配方的额外产物，请检查 Host、配方 ID 和读取器')
  // Fetch the editable declaration only after querying the actual manager.
  const search=await mcrg.search({id,type:'recipe',nested:true})
  if(!search.complete||search.rows.length!==1)throw Error('需要一份明确的原配方，请先检查同 ID 的覆盖来源')
  const path=search.rows[0].path
  const original=JSON.parse(await mcrg.cat(path))
  if(original.type!=='create:crushing'||!Array.isArray(original.results))throw Error('原配方结构不匹配')
  if(live){
    const outputs=live.outputs??[]
    const mismatch=live.serializer!==original.type||live.extensions?.create?.duration!==original.processingTime||
      original.ingredients?.length!==1||live.ingredients?.length!==1||live.ingredients[0].total!==1||
      live.ingredients[0].choices[0]?.id!==original.ingredients[0].item||
      outputs.length!==original.results.length||outputs.some((value,i)=>{
        const stored=original.results[i]
        return value.id!==stored.item||value.count!==(stored.count??1)||value.chance!==(stored.chance??1)
      })
    if(mismatch)throw Error('运行时与待编辑声明有差异，请核对实例、脚本和覆盖来源')
  }
  const candidate=structuredClone(original)
  const selected=candidate.results.filter((row:{item?:string})=>row.item===item)
  if(selected.length!==1||typeof selected[0].chance!=='number')throw Error('目标产物缺失、重复或缺少概率')
  const before=selected[0].chance
  selected[0].chance=desired
  const code=[
    'ServerEvents.recipes(event => {',
    '  event.remove({id: '+JSON.stringify(id)+'})',
    '  event.custom('+JSON.stringify(candidate)+').id('+JSON.stringify(id)+')',
    '})'
  ].join('\n')
  // mcdev also sends the literal in event.custom to the loaded serializer.
  const result=await (host?.dev??mcdev).check({path:'kubejs/server_scripts/change_gravel.js',content:code})
  console.log(JSON.stringify({id,path,source:page?.source??"file",item,before,after:desired,outputs:candidate.results,code,result}))
  if(!result.ok)process.exitCode=result.errors?1:3
}finally{host?.close()}
