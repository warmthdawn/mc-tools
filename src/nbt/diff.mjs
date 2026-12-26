import {fail,integer} from '../common/cli.mjs'
import {types,at} from './codec.mjs'
import {stringify} from './text.mjs'

function preview(node){
  if(!node)return null
  const {type,value,element}=node
  const info={type:types[type]}
  if(type===10)return {...info,size:value.size}
  if(Array.isArray(value))return {...info,size:value.length,element:types[element]}
  if(type===8 && value.length>256)return {...info,size:value.length,truncated:true,preview:value.slice(0,256)}
  return {...info,snbt:stringify(node).snbt}
}

export function diff(before,after,{path='',limit=50}={}){
  limit=integer(limit,'limit',1,1000)
  function select(root){
    try{return at(root,path)}catch(e){if(e.code!=='missing_field')throw e}
  }
  const left=select(before),right=select(after)
  if(!left&&!right)fail('missing_field','两边都没有字段 '+path)
  const rows=[]
  let truncated=false
  function visit(a,b,p,depth){
    if(depth>256)fail('invalid_nbt','NBT 嵌套过深')
    if(a&&b&&a.type===b.type&&a.element===b.element){
      if(a.type===10){
        const child=k=>p+'/'+k.replaceAll('~','~0').replaceAll('/','~1')
        for(const [k,v] of a.value){
          visit(v,b.value.get(k),child(k),depth+1)
          if(truncated)return
        }
        for(const [k,v] of b.value)if(!a.value.has(k)){
          visit(undefined,v,child(k),depth+1)
          if(truncated)return
        }
        return
      }
      if(Array.isArray(a.value)){
        for(let i=0,n=Math.max(a.value.length,b.value.length);i<n&&!truncated;i++)
          visit(a.value[i],b.value[i],p+'/'+i,depth+1)
        return
      }
      if(Object.is(a.value,b.value))return
    }
    if(rows.length===limit){truncated=true;return}
    rows.push({path:p,before:preview(a),after:preview(b)})
  }
  visit(left,right,path,0)
  return {changed:rows.length!==0,truncated,rows}
}
