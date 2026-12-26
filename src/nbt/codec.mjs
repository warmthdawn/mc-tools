import { fail } from '../common/cli.mjs'

export const types=['end','byte','short','int','long','float','double','byte_array','string','list','compound','int_array','long_array']
export const elements={7:1,11:3,12:4}
export const MAX=64*1024*1024
const sizes=[0,1,2,4,8,4,8]
const primitives=['','Int8','Int16BE','Int32BE','BigInt64BE','FloatBE','DoubleBE']
const bad=msg=>fail('invalid_nbt',msg)

// Java Edition writes DataOutput.writeUTF. It uses UTF-16 surrogate pairs and modified NUL.
function readString(data) {
  const parts=[]
  for(let i=0;i<data.length;){
    const first=data[i++]
    if(first<128){parts.push(String.fromCharCode(first));continue}
    if(first<192||first>=240)bad('无效的 modified UTF-8')
    const next=()=>{
      const n=data[i++]
      if((n&192)!==128)bad('截断的 modified UTF-8')
      return n&63
    }
    parts.push(String.fromCharCode(first<224?((first&31)<<6)|next():((first&15)<<12)|(next()<<6)|next()))
  }
  return parts.join('')
}
function encodeString(text){
  const bytes=[]
  if(text.length>65535)bad('字符串超过 65535 字节')
  for(let i=0;i<text.length;i++){
    const cp=text.charCodeAt(i)
    if(cp>0&&cp<128)bytes.push(cp)
    else if(cp<2048)bytes.push(192|(cp>>6),128|(cp&63))
    else bytes.push(224|(cp>>12),128|((cp>>6)&63),128|(cp&63))
  }
  if(bytes.length>65535)bad('字符串超过 65535 字节')
  const result=Buffer.allocUnsafe(2+bytes.length)
  result.writeUInt16BE(bytes.length)
  result.set(bytes,2)
  return result
}

export function binary(data) {
  let p=0,count=0
  function take(n){
    if(n<0||p+n>data.length)bad('在字节 '+p+' 处遇到截断数据')
    const start=p
    p+=n
    return start
  }
  const tagId=()=>data[take(1)]
  const text=()=>{
    const n=data.readUInt16BE(take(2)), i=take(n)
    return readString(data.subarray(i,i+n))
  }
  const length=()=>{
    const n=data.readInt32BE(take(4))
    if(n<0||n>2_000_000)bad('列表或数组长度超限 '+n)
    return n
  }
  function read(type,depth){
    if(depth>256||++count>2_000_000)bad('NBT 过深或条目过多')
    if(type>=1 && type<=6){
      const offset=take(sizes[type])
      return {type,value:data['read'+primitives[type]](offset),raw:data.subarray(offset,p)}
    }
    if(type===8)return {type,value:text()}
    if(type===10){
      const value=new Map()
      for(;;){
        const id=tagId()
        if(id===0)return {type,value}
        const key=text()
        if(value.has(key))bad('重复键 '+key)
        value.set(key,read(id,depth+1))
      }
    }
    if(type===9 || elements[type]){
      const element=type===9?tagId():elements[type], size=length()
      if(!types[element] || (!element&&size))bad('无效列表元素类型')
      if(sizes[element]*size>data.length-p)bad('数组长度超过剩余输入')
      const value=[]
      for(let i=0;i<size;i++)value.push(read(element,depth+1))
      return {type,element,value}
    }
    bad('未知标签 '+type)
  }
  const type=tagId(),name=text(),root=read(type,0)
  if(p!==data.length)bad('NBT 根标签后存在多余字节')
  return {name,root}
}

export function encode(root,name=''){
  const chunks=[]
  let length=0
  function put(b){
    if((length+=b.length)>MAX)bad('二进制输出超过 64 MiB')
    chunks.push(b)
  }
  function head(type,text){
    put(Buffer.from([type]))
    put(encodeString(text))
  }
  let count=0
  function write(node,depth=0){
    if(depth>256||++count>2_000_000)bad('NBT 过深或条目过多')
    const {type,value,element}=node
    if(!Number.isInteger(type)||type<1||type>12)bad('无效的标签类型')
    if(type>=1&&type<=6){
      if(type===4&&(typeof value!=='bigint'||BigInt.asIntN(64,value)!==value))bad('Long 数值无效')
      if(type!==4&&(typeof value!=='number'||(type<=3&&!Number.isInteger(value))))bad('数值类型无效')
      if(Buffer.isBuffer(node.raw)&&node.raw.length===sizes[type]&&Object.is(node.raw['read'+primitives[type]](0),value))
        return put(node.raw)
      const b=Buffer.allocUnsafe(sizes[type])
      b['write'+primitives[type]](value)
      put(b)
    }else if(type===8) put(encodeString(value))
    else if(type===10){
      for(const [key,entry] of value){head(entry.type,key);write(entry,depth+1)}
      put(Buffer.from([0]))
    }else{
      const expected=type===9?element:elements[type]
      if(!Array.isArray(value)||!Number.isInteger(expected)||!types[expected]||(!expected&&value.length)||
         value.some(child=>child.type!==expected))bad('列表或数组元素类型不匹配')
      if(type===9)put(Buffer.from([element]))
      const n=Buffer.allocUnsafe(4)
      n.writeInt32BE(value.length)
      put(n)
      for(const entry of value)write(entry,depth+1)
    }
  }
  head(root.type,name)
  write(root)
  return Buffer.concat(chunks,length)
}

export function at(root,pointer=''){
  if(!pointer)return root
  if(!pointer.startsWith('/')||/~(?![01])/.test(pointer))fail('invalid_pointer','需要 JSON Pointer，例如 /Data/LevelName')
  let node=root
  for(const item of pointer.slice(1).split('/')){
    const key=item.replaceAll('~1','/').replaceAll('~0','~')
    if(node.type===10)node=node.value.get(key)
    else if(Array.isArray(node.value)&&/^(0|[1-9]\d*)$/.test(key))node=node.value[Number(key)]
    else node=undefined
    if(!node)fail('missing_field','字段不存在 '+pointer)
  }
  return node
}
