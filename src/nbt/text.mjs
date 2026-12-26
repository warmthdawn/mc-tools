import {fail} from '../common/cli.mjs'
import {elements} from './codec.mjs'

const suffix=['','b','s','','L','f','d']
const arrayTags={7:'B',11:'I',12:'L'}
const listTypes={B:7,I:11,L:12}
const word=/^[A-Za-z0-9._+-]+$/

function scalar(token,bad){
  if(/^(?:true|false)$/i.test(token))return {type:1,value:Number(token.toLowerCase()==='true')}
  const int=token.match(/^([+-]?(?:0|[1-9]\d*))([bsl]?)$/i)
  if(int){
    const type=({b:1,s:2,l:4})[int[2].toLowerCase()]??3
    if(int[1].length>21)bad('整数越界')
    const n=BigInt(int[1]), bits=2**(type+2)
    if(BigInt.asIntN(bits,n)!==n)bad('整数越界 '+token)
    return {type,value:type===4?n:Number(n)}
  }
  const fl=token.match(/^([+-]?(?:\d+\.?\d*|\.\d+)(?:e[+-]?\d+)?)([fd]?)$/i)
  if(fl){
    const type=fl[2].toLowerCase()==='f'?5:6
    const value=type===5?Math.fround(Number(fl[1])):Number(fl[1])
    if(!Number.isFinite(value))bad('浮点数越界 '+token)
    return {type,value}
  }
  return {type:8,value:token}
}

export function parseText(text){
  let p=0,count=0
  function bad(msg){
    const lines=text.slice(0,p).split('\n')
    fail('invalid_snbt',msg+' (行 '+lines.length+'，列 '+(lines.at(-1).length+1)+')')
  }
  const peek=()=>{while(p<text.length&&/\s/.test(text[p]))p++; return text[p]}
  const accept=c=>{if(peek()!==c)return false;p++;return true}
  const expect=c=>{if(!accept(c))bad('需要 '+c)}
  function string(){
    const quote=peek()
    if(quote==='"'||quote==="'"){
      p++
      let result=''
      while(p<text.length){
        const c=text[p++]
        if(c===quote)return result
        if(c==='\\'){
          if(text[p]!==quote && text[p]!=='\\')bad('无效字符串转义')
          result+=text[p++]
        }else result+=c
      }
      bad('缺少闭合引号')
    }
    const start=p
    while(p<text.length&&word.test(text[p]))p++
    if(start===p)bad('需要一个值或键名')
    return text.slice(start,p)
  }
  function read(depth){
    if(++count>2_000_000||depth>256)bad('SNBT 过深或条目过多')
    if(accept('{')){
      const value=new Map()
      while(!accept('}')){
        const key=string()
        if(value.has(key))bad('重复键 '+key)
        expect(':')
        value.set(key,read(depth+1))
        if(!accept(',')){expect('}');break}
      }
      return {type:10,value}
    }
    if(accept('[')){
      const c=peek()
      const type=listTypes[c]&&text[p+1]===';'?listTypes[c]:9
      if(type!==9)p+=2
      let element=elements[type]??0
      const value=[]
      while(!accept(']')){
        const node=read(depth+1)
        element ||= node.type
        if(node.type!==element)bad('同一列表中的元素类型必须一致')
        value.push(node)
        if(!accept(',')){expect(']');break}
      }
      return {type,value,element}
    }
    if(peek()==='"'||peek()==="'")return {type:8,value:string()}
    return scalar(string(),bad)
  }
  const root=read(0)
  if(peek()!==undefined)bad('根标签后有多余的输入')
  return {root,name:''}
}

const quote=s=>'"'+s.replaceAll('\\','\\\\').replaceAll('"','\\"')+'"'
export function stringify(root,pretty=false){
  const warnings=new Set()
  function text({type,value,element},depth){
    if(type===8)return quote(value)
    if(type<=6){
      if(type>=5 && !Number.isFinite(value))warnings.add('non_finite_float')
      return (Object.is(value,-0)?'-0':String(value))+suffix[type]
    }
    const indent=pretty?'\n'+'  '.repeat(depth+1):''
    const parts=[]
    if(type===10)for(const [key,child] of value)
      parts.push((word.test(key)?key:quote(key))+ (pretty?': ':':')+text(child,depth+1))
    else {
      if(type===9 && !value.length && element)warnings.add('empty_list_element_type')
      for(const child of value)parts.push(text(child,depth+1))
    }
    const begin=type===10?'{':type===9?'[':'['+arrayTags[type]+';'
    const end=type===10?'}':']'
    return begin+(parts.length?indent+parts.join(','+indent)+(pretty?'\n'+'  '.repeat(depth):''):'')+end
  }
  const snbt=text(root,0)
  return {snbt,warnings:[...warnings]}
}
