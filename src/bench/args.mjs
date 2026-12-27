import { parseArgs } from 'node:util'
import { fail, integer, cli } from '../common/cli.mjs'
import { openTransport } from './transport.mjs'

const jsonValues=new Set(['params','center','where','pos','uv','point','select','request','refs','args','sequence','to','path','fromPoint','target','options'])
const unsigned=new Set(['seconds','limit','offset','radius','slot','index','ticks','scan','duration','after','wait','timeout','count','maxTicks','interval','distance','revision','mods','permission'])
const floats=new Set(['x','y','z','dx','dy','yaw','pitch','amount','tolerance'])
const booleans=new Set(['details','content','mixins','includeHidden','nbt','follow','sprint','sneak','jump','exact','confirm','recursive'])
const camel=s=>s.replace(/-([a-z])/g,(_,letter)=>letter.toUpperCase())
const kebab=s=>s.replace(/[A-Z]/g,letter=>'-'+letter.toLowerCase())
export function json(value,key='args'){
  try{return JSON.parse(value)}catch{fail('invalid_json','--'+kebab(key)+' 需要有效的 JSON')}
}
export function allowed(values,fields=[]){
  for(const key of Object.keys(values)) if(!fields.includes(key))
    fail('bad_filter','本操作不接受 --'+kebab(key)+'，可用 '+(fields.map(k=>'--'+kebab(k)).join(' ')||'无附加参数'))
}
export function required(values,...fields){
  for(const key of fields)if(values[key]===undefined)fail('missing_argument','需要 --'+kebab(key))
}
export function argumentsFor(args,keys,opts={}){
  const options={help:{type:'boolean',short:'h'},json:{type:'boolean'},session:{type:'string'},'timeout-ms':{type:'string'}}
  for(const key of new Set([...keys,'args'])){
    options[kebab(key)]={type:booleans.has(key)?'boolean':'string'}
  }
  const {values,positionals}=parseArgs({args,options,allowPositionals:true})
  if(values.help)return {help:true}
  const payload=values.args?json(values.args):{}
  if(!payload||Array.isArray(payload)||typeof payload!=='object')fail('invalid_json','--args 需要 JSON 对象')
  for(const [key,value] of Object.entries(values)){
    if(['timeout-ms','session','help','json','args'].includes(key))continue
    const name=camel(key)
    if(Object.hasOwn(payload,name))fail('usage','重复的 --'+key)
    if(!value&&value!=='')fail('usage','缺少 --'+key)
    if(jsonValues.has(name))payload[name]=json(value,name)
    else if(unsigned.has(name))payload[name]=integer(value,'--'+key)
    else if(floats.has(name)){
      if(!value.trim()||!Number.isFinite(Number(value)))fail('usage','--'+key+' 需要有限数值')
      payload[name]=Number(value)
    }else payload[name]=value
  }
  return {payload,positionals,directory:values.session??process.env.MCBENCH_DIR,
    timeoutMs:integer(values['timeout-ms']??opts.timeout??15000,'--timeout-ms',1,300000)}
}
export function emit(data){
  process.stdout.write(JSON.stringify(data)+'\n')
}
export async function runtimeCLI(name,action){
  const argv=process.argv.slice(2)
  await cli(name,()=>action(argv),argv.includes('--json')?argv:[...argv,'--json'])
}
export async function request(parsed,op,payload){
  const connection=await openTransport(parsed.directory,{timeoutMs:parsed.timeoutMs})
  try{return await connection.call(op,payload)}
  finally{connection.close()}
}
