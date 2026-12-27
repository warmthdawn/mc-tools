import { parseArgs } from 'node:util'
import pkg from '../../package.json' with {type:'json'}

export function printVersion(tool,args=process.argv.slice(2)){
  if(!args.includes('--version') || args.some(a=>a!=='--version'&&a!=='--json'))return false
  console.log(args.includes('--json')?JSON.stringify({tool,version:pkg.version}):tool+' '+pkg.version)
  return true
}

export function parse(args, strings=[], flags=[], repeated=[]) {
  const options = { help:{type:'boolean',short:'h'}, json:{type:'boolean'} }
  for (const name of strings) options[name] = {type:'string', multiple:repeated.includes(name)}
  for (const name of flags) options[name] = {type:'boolean'}
  const {values, positionals} = parseArgs({args, options, allowPositionals:true})
  for (const [key,value] of Object.entries(values)) {
    if (value==='' || Array.isArray(value) && value.includes('')) fail('usage', '缺少参数 --'+key)
  }
  return {values, positionals}
}

export function fail(code,message,detail) {
  throw Object.assign(new Error(message), {code,detail})
}

export function integer(value, label, low=0, high=Number.MAX_SAFE_INTEGER) {
  const n=Number(value)
  if (!/^-?\d+$/.test(String(value)) || !Number.isSafeInteger(n) || n<low || n>high)
    fail('usage',label+' 需要 '+low+' 至 '+high+' 之间的整数')
  return n
}

export async function cli(tool, action, args=process.argv.slice(2)) {
  if(printVersion(tool))return
  process.stdout.on('error', err=>{if(err.code==='EPIPE') process.exit(0); throw err})
  try {
    process.exitCode = await action(args) ?? 0
  } catch (err) {
    if (process.env.MCTOOLS_DEBUG) throw err
    const error = {code:err.code??'invalid_request',message:err.message,detail:err.detail}
    if (args.includes('--json')) console.log(JSON.stringify({ok:false,tool,error}))
    else console.error(tool+' ['+error.code+'] '+error.message)
    process.exitCode=2
  }
}
