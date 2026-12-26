// Keep JSON.parse as the decoder. Record source offsets for diagnostic JSON Pointers and duplicate keys.
const quoted=/"(?:[^"\\\x00-\x1f]|\\(?:["\\/bfnrt]|u[\da-fA-F]{4}))*"/y
const literal=/(?:true|false|null|-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?)/y
const white=/[ \r\n\t]*/y
export const pointerPart=value=>String(value).replaceAll('~','~0').replaceAll('/','~1')
// A streaming visitor sees every decoded name and string, including duplicates
// that JSON.parse alone would silently overwrite. Callers decide what to index.
export function parseLocated(source,report,{onString,track=true}={}){
  const locations=new Map()
  const lines=[0]
  for(const match of source.matchAll(/\r\n?|\n/g))lines.push(match.index+match[0].length)
  function locate(offset){
    let low=0,high=lines.length
    while(low+1<high){
      const mid=low+Math.floor((high-low)/2)
      if(lines[mid]<=offset)low=mid
      else high=mid
    }
    return {line:low+1,column:offset-lines[low]+1}
  }
  let i=0
  function match(re){
    re.lastIndex=i
    const token=re.exec(source)
    if(token)i=re.lastIndex
    return token?.[0]
  }
  function expect(c){
    match(white)
    if(source[i]!==c)throw Error('需要 '+c)
    i++
  }
  function value(path,depth){
    if(depth>128)throw Error('JSON 嵌套超过 128 层')
    match(white)
    if(track&&locations.size<65536)locations.set(path,i)
    if(match(literal))return
    const token=match(quoted)
    if(token){
      if(onString)onString(JSON.parse(token),path,'value')
      return
    }
    const start=source[i]
    if(start!=='['&&start!=='{')throw Error('需要有效 JSON 值')
    const object=start==='{',end=object?'}':']',keys=object?new Set():null
    i++
    match(white)
    if(source[i]===end){i++;return}
    for(let index=0;;index++){
      let key=index
      if(object){
        match(white)
        const at=i,token=match(quoted)
        if(!token)throw Error('需要双引号字段名')
        key=JSON.parse(token)
        if(keys.has(key))report('duplicate_key','重复的字段 '+key,{...locate(at),pointer:path+'/'+pointerPart(key),stage:'parse'})
        keys.add(key)
        expect(':')
      }
      const child=path+'/'+pointerPart(key)
      if(object)onString?.(key,child,'key')
      value(child,depth+1)
      match(white)
      if(source[i]===end){i++;return}
      expect(',')
    }
  }
  try{
    value('',0)
    match(white)
    if(i!==source.length)throw Error('JSON 末尾有多余内容')
    return {object:JSON.parse(source),location:p=>locations.has(p)?locate(locations.get(p)):{}}
  }catch(error){
    report('json_syntax',error.message,{stage:'parse',...locate(i)})
    return {location:()=>({})}
  }
}
