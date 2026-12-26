const resourceId = /^#?[a-z0-9_.-]+:[a-z0-9_./-]+$/
export const recipePath=/(?:^|\/)data\/([^/]+)\/(recipes?)\/(.+)\.json$/i

// The scan has no recipe vocabulary. All fields, array elements and object
// keys are visited before any assignment of roles, even for unknown serializers.
export function referenceTerms(refs=[],recipe={}) {
  const ids=new Set(refs)
  for(const id of [recipe.input,recipe.output])if(id){
    ids.add(id)
    if(id.startsWith('#'))ids.add(id.slice(1))
  }
  if([...ids].some(id=>!resourceId.test(id)) ||
    (recipe.type && (!resourceId.test(recipe.type)||recipe.type.startsWith('#'))))
    throw Error('需要完整的 namespace:path 或 #namespace:path，配方类型不能是标签')
  return ids
}

const inputSlots=new Set(['ingredient','ingredients','key'])
const outputSlots=new Set(['result','results'])
const smithing=new Set(['minecraft:smithing','minecraft:smithing_transform','minecraft:smithing_trim'])
const ids=new Set(['item','id','fluid','tag'])
const unescape=s=>s.replaceAll('~1','/').replaceAll('~0','~')

// Role hints describe a written slot, never a claim about a loaded recipe.
// Unrecognized paths remain searchable, including IDs used as object keys.
export function slot(obj,hit) {
  if(hit.part!=='value')return
  const [top,...parts]=hit.location.slice(1).split('/').map(unescape)
  let role
  if(inputSlots.has(top))role='input'
  else if(outputSlots.has(top))role='output'
  else if(smithing.has(obj.type)&&['base','addition','template'].includes(top))role='input'
  else return
  let field=top,v=obj[top]
  if(top==='key'){
    if(!parts.length||!v||Array.isArray(v)||typeof v!=='object')return
    const k=parts.shift()
    field+='.'+k
    v=v[k]
  }
  while(Array.isArray(v)&&parts.length){
    const i=parts.shift()
    field+='['+i+']'
    v=v[i]
  }
  if(!parts.length&&v===hit.ref)
    return {role,field,value:v,location:hit.location,...(field==='result'&&typeof obj.count==='number'?{count:obj.count}:{})}
  if(parts.length!==1||!ids.has(parts[0])||v?.[parts[0]]!==hit.ref)return
  const value={}
  for(const k of ['item','id','fluid','tag','count','amount','chance'])
    if(typeof v[k]==='string'||typeof v[k]==='number')value[k]=v[k]
  return {role,field,value,location:hit.location}
}

// Multiple filters are conjunctive at the document level. Keep uncertain
// evidence separate from direct matches, including for --ids and group counts.
export function selectRecipe(obj,refs,terms){
  const roles=['input','output'].filter(k=>terms[k])
  const direct={input:[],output:[]},unknown={}
  for(const hit of refs){
    if(hit.part==='value'&&hit.location==='/type')continue
    const entry=slot(obj,hit)
    const tag=entry&&hit.location.endsWith('/tag')&&typeof entry.value==='object'
    const id=tag&&!hit.ref.startsWith('#')?'#'+hit.ref:hit.ref
    for(const role of roles){
      if(id!==terms[role]&&(entry||'#'+hit.ref!==terms[role]))continue
      if(entry?.role===role)direct[role].push(entry)
      else if(!entry)unknown[role]??=hit
    }
  }
  if(roles.some(k=>!direct[k].length&&!unknown[k]))return
  const unresolved=roles.filter(k=>unknown[k]).map(role=>({role,...unknown[role]}))
  const matched=roles.every(k=>direct[k].length>0)
  const matches=roles.flatMap(k=>direct[k].slice(0,4))
  return {matched,unresolved,matches,omitted:direct.input.length+direct.output.length-matches.length}
}
