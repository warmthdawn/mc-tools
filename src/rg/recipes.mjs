const resourceId = /^#?[a-z0-9_.-]+:[a-z0-9_./-]+$/

// Exact slots in a JSON declaration. Keep chance/count as written, including zero.
// Do not expand tags, run scripts, or treat a matching recipe ID as an output.
function slots(obj,role,term) {
  const matches=[]
  function visit(field,v) {
    if (Array.isArray(v)) return v.forEach((x,i)=>visit(field+'['+i+']',x))
    if (typeof v==='string' && v===term)
      matches.push({field,value:v,...(field==='result' && typeof obj.count==='number'?{count:obj.count}:{})})
    if (!v || typeof v!=='object') return
    if (v.item===term || v.id===term || v.fluid===term || (typeof v.tag==='string' && '#'+v.tag===term)) {
      const value={}
      for (const k of ['item','id','fluid','tag','count','amount','chance'])
        if (typeof v[k]==='string' || typeof v[k]==='number') value[k]=v[k]
      matches.push({field,value})
    }
  }
  if (role==='output') {
    visit('result',obj.result)
    visit('results',obj.results)
  } else {
    visit('ingredient',obj.ingredient)
    visit('ingredients',obj.ingredients)
    if (obj.key && typeof obj.key==='object')
      for (const [k,v] of Object.entries(obj.key)) visit('key.'+k,v)
  }
  return matches
}

export function directRecipes(resources,term) {
  if (!term || !Object.keys(term).length || Object.entries(term).some(([k,v])=>
      !['type','input','output'].includes(k) || typeof v!=='string' || !resourceId.test(v) ||
      (k==='type' && v.startsWith('#')))) throw Error('Expected recipe type, input or output ID')
  const rows=[]
  for (const {kind,source,id,obj} of resources) {
    if (kind!=='recipe' || (term.type && term.type!==obj.type)) continue
    const inputs=term.input ? slots(obj,'input',term.input) : []
    if (term.input && !inputs.length) continue
    const outputs=term.output ? slots(obj,'output',term.output) : []
    if (term.output && !outputs.length) continue
    const matches=[...inputs.slice(0,4),...outputs.slice(0,4)]
    rows.push({source,id,type:obj.type,matches,omitted:inputs.length+outputs.length-matches.length,
      conditional:obj.conditions!==undefined})
  }
  return rows
}
