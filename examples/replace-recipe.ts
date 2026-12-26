import {mcbench,mcdev,mcrg} from 'mc-tools'

// Preview only. No file writes and no script execution.
const id='create:crushing/gravel'
const item='minecraft:flint'
const desired=Number(process.argv[2]??0.2)
if(!Number.isFinite(desired)||desired<0||desired>1)throw Error('概率需要在 0 到 1 之间')
const search=await mcrg.search({id})
const sources=search.rows.filter(row=>row.resource?.domain==='recipes')
if(!search.complete||sources.length!==1)throw Error('需要一份明确的原配方，请先检查同 ID 的覆盖来源')
const path=sources[0].path
const original=JSON.parse(await mcrg.cat(path))
if(original.type!=='create:crushing'||!Array.isArray(original.results))throw Error('原配方结构不匹配')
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
const host=process.env.MCBENCH_DIR?await mcbench.connect():undefined
try{
  const files={
    'kubejs/server_scripts/change_gravel.js':code,
    'data/create/recipes/crushing/gravel.json':JSON.stringify(candidate)
  }
  // The JSON file here exercises the serializer. Only the JS would be installed.
  const result=await (host?.dev??mcdev).check({files})
  console.log(JSON.stringify({id,path,item,before,after:desired,outputs:candidate.results,code,result}))
  if(!result.ok)process.exitCode=result.errors?1:3
}finally{host?.close()}
