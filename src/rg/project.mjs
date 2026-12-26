import { parseLocated, pointerPart } from '../common/json.mjs'
import { recipePath, selectRecipe, slot } from './recipes.mjs'

// One row per observation, not a fabricated line number in a source file.
export function document(path,source,rows,meta) {
  const data=Buffer.from(rows.map(r=>r.text.replace(/[\r\n]/g,c=>c==='\n'?'\\n':'\\r')+'\n').join(''))
  return {path,source,data,rows,meta}
}
export function fields(object,field) {
  // Each pointer gets a range of states. Visit a location just once even if
  // several selectors (or several paths through a recursive wildcard) match.
  const parts=[],starts=new Set()
  for(const path of (Array.isArray(field)?field:[field??'**'])){
    const tokens=path.replace(/^\//,'').split('/')
    if(tokens.length>64)throw Error('字段路径过长')
    starts.add(parts.length)
    parts.push(...tokens,null)
  }
  const rows=[]
  function walk(value,loc,states,depth) {
    if(depth>128 || rows.length>100000) throw Error('JSON 过深或命中字段过多，请缩小范围')
    const branch=value!==null && typeof value==='object'
    let matched=false
    for(const n of states){
      if(parts[n]==='**')states.add(n+1)
      if(parts[n]===null&&(!branch||parts[n-1]!=='**'))matched=true
    }
    if(matched){
      rows.push({loc,text:typeof value==='string'?value:JSON.stringify(value),record:value})
    }
    if(!branch)return
    for(const key of Object.keys(value)){
      const name=pointerPart(key),next=new Set()
      for(const n of states){
        if(parts[n]==='**')next.add(n)
        else if(parts[n]==='*'||parts[n]===name)next.add(n+1)
      }
      if(next.size)walk(value[key],loc+'/'+name,next,depth+1)
    }
  }
  walk(object,'',starts,0)
  return rows
}
function recipe(d,obj,refs,o,state,id) {
  const row=selectRecipe(obj,refs,o.recipe)
  if(!row)return o['files-without-match']||o['include-zero']?document(d.path,'recipe',[]):undefined
  if(row.unresolved.length){
    state.unresolved++
    if(state.examples.length<3)state.examples.push({path:d.path,id,...row.unresolved[0]})
  }
  if(!row.matched)return
  const {matches,omitted}=row,type=obj.type,conditional=obj.conditions!==undefined
  const text=[id,type,...matches.map(m=>m.field+'='+JSON.stringify(m.value)+(m.count==null?'':' count='+m.count)),
    omitted?'…+'+omitted:'',conditional?'[conditional]':''].filter(Boolean).join(' ')
  return document(d.path,'recipe',[{text,record:{id,type,matches,conditional,omitted}}])
}

function decode(raw,o,state,path){
  if(!o.acceptRef&&!o.recipe)return {obj:JSON.parse(raw)}
  const refs=[]
  let chars=0
  const {object:obj}=parseLocated(raw,(code,message,pos)=>{
    if(code==='duplicate_key')state.warn(path+':'+pos.line+' '+message)
    else throw Error(message+' (line '+pos.line+')')
  },{track:false,onString(ref,location,part){
    if(!o.acceptRef?.(ref))return
    chars+=location.length+ref.length
    if(refs.length>=100000||chars>16*1024*1024)throw Error('JSON 引用过多，请缩小范围')
    refs.push({ref,location,part})
  }})
  return {obj,refs}
}

function refRows({obj,refs},id){
  return refs.map(hit=>{
    const {part,ref,location}=hit
    const entry=id?slot(obj,hit):undefined
    const role=id?(part==='value'&&location==='/type'?'type':entry?.role??'unknown'):undefined
    const record={ref,part,id,role}
    if(entry){
      const details=typeof entry.value==='object'?entry.value:entry
      for(const key of ['count','amount','chance'])if(details[key]!=null)record[key]=details[key]
    }
    return {loc:location,text:[part,ref,role].filter(Boolean).join(' '),record}
  })
}

function project(d,o,state) {
  const source=d.archive?'archive':d.path==='<stdin>'?'stdin':'file'
  if(d.name.endsWith('.class')){
    if(o.field||o.ref)throw Error('JSON 查询不能用于字节码，请用 -t class')
    return document(d.path,'class',constants(d.data))
  }
  if(!o.field&&!o.ref&&!o.recipe)return {path:d.path,source,data:d.data}
  const raw=d.data.toString().replace(/^\uFEFF/,'')
  let data,lines=(o.field||o.ref)&&/\.(jsonl|ndjson)$/i.test(d.name)
  if(!lines) {
    try{data=decode(raw,o,state,d.path)}
    catch(e){
      if(d.path!=='<stdin>' || !(o.field||o.ref) || !raw.trim().includes('\n'))throw e
      lines=true
    }
  }
  if(lines) {
    const rows=[]
    for(const [i,line] of raw.split('\n').entries()) {
      if(!line.trim())continue
      try{
        const item=decode(line,o,state,d.path+':'+(i+1))
        const selected=o.ref?refRows(item):fields(item.obj,o.field)
        for(const r of selected)rows.push({...r,loc:'L'+(i+1)+r.loc})
      }catch(e){state.warn(d.path+':'+(i+1)+' '+e.message)}
    }
    return document(d.path,source,rows)
  }
  if(o.field)return document(d.path,source,fields(data.obj,o.field))
  const path=d.logical.match(recipePath)
  const id=path?path[1]+':'+path[3]:undefined
  const {obj,refs}=data
  if(o.recipe&&(!o.ref||o.recipe.type)){
    if(!obj||typeof obj!=='object'||Array.isArray(obj))throw Error('需要配方 JSON 对象')
    if(o.recipe.type&&obj.type!==o.recipe.type)return
  }
  const result=o.ref?document(d.path,source,refRows(data,id)):recipe(d,obj,refs,o,state,id)
  if(result&&id)result.recipeType=obj?.type
  return result
}
export function* projectAll(docs,o,state) {
  for (const d of docs) {
    let result
    try{result=project(d,o,state)}catch(e){state.warn(d.path+' '+e.message);continue}
    if(result && (result.data.length || o['files-without-match'] || o['include-zero'])){
      result.resource=d.resource
      yield result
    }
  }
}

// A JVM CONSTANT_Utf8 stores UTF-16 code units in modified UTF-8.
function utf(b) {
  if(!b.includes(0xc0) && !b.includes(0xed))return b.toString()
  let text=''
  for(let i=0;i<b.length;){
    const a=b[i++]
    if(a<128)text+=String.fromCharCode(a)
    else if((a&224)===192 && i<b.length)text+=String.fromCharCode(((a&31)<<6)|(b[i++]&63))
    else if((a&240)===224 && i+1<b.length)text+=String.fromCharCode(((a&15)<<12)|((b[i++]&63)<<6)|(b[i++]&63))
    else throw Error('invalid JVM string')
  }
  return text
}
const widths=[0,0,0,4,4,8,8,2,2,4,4,4,4,0,0,3,2,4,4,2,2]
function constants(data) {
  if(data.readUInt32BE(0)!==0xcafebabe)throw Error('invalid class')
  const n=data.readUInt16BE(8),rows=[]
  for(let i=1,p=10;i<n;i++){
    const tag=data[p++]
    if(tag===1){
      const size=data.readUInt16BE(p);p+=2
      if(p+size>data.length)throw Error('truncated class')
      const text=utf(data.subarray(p,p+size)).replace(/[\0-\x08\x0b\x0c\x0e-\x1f\x7f]/g,' ')
      rows.push({loc:'cp['+i+']',text})
      p+=size
    }else{
      if(!widths[tag])throw Error('unknown constant tag '+tag)
      p+=widths[tag]
      if(p>data.length)throw Error('truncated class')
      if(tag===5 || tag===6)i++
    }
  }
  return rows
}
