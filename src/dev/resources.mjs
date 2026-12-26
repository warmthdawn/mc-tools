import {pointerPart} from '../common/json.mjs'
import {crc32} from 'node:zlib'

export function checkPng(bytes){
  if(!Buffer.isBuffer(bytes)||bytes.length<45||bytes.readBigUInt64BE(0)!==0x89504e470d0a1a0an)throw Error('PNG 文件头无效')
  let offset=8,data=false,dimensions
  while(offset+12<=bytes.length){
    const length=bytes.readUInt32BE(offset),name=bytes.toString('latin1',offset+4,offset+8)
    if(offset+12+length>bytes.length)throw Error('PNG 数据块被截断')
    if(crc32(bytes.subarray(offset+4,offset+8+length))!==bytes.readUInt32BE(offset+8+length))throw Error(name+' 校验失败')
    if(offset===8){
      if(name!=='IHDR'||length!==13)throw Error('缺少 IHDR')
      dimensions=[bytes.readUInt32BE(16),bytes.readUInt32BE(20)]
      if(!dimensions.every(x=>x>0&&x<=32768))throw Error('贴图尺寸无效')
    }
    if(name==='IDAT')data=true
    offset+=length+12
    if(name==='IEND'&&length===0&&data&&offset===bytes.length)return dimensions
  }
  throw Error('PNG 没有完整图像数据')
}
export function validId(id){
  return /^[a-z0-9_.-]+:[a-z0-9_./-]+$/.test(id)&&!id.split(/[:/]/).some(x=>!x||x==='.'||x==='..')
}
export function describeJson(file,obj,report){
  const {asset,path}=file
  const leaf=asset?.file??''
  const refs=[]
  function ref(value,folder,suffix,pointer){
    if(typeof value!=='string'||!value){report('reference_type','资源引用需要非空字符串',{pointer});return}
    const raw=value.includes(':')?value:'minecraft:'+value
    if(!validId(raw)){report('bad_resource_id','资源 ID 无效 '+raw,{pointer});return}
    if(folder==='models'&&raw.startsWith('minecraft:builtin/'))return
    const [ns,local]=raw.split(':')
    refs.push({id:ns+':'+folder+'/'+local+suffix,pointer})
  }
  if(!obj||typeof obj!=='object'||Array.isArray(obj)){
    if(file.type!=='json')report('expected_object','此处需要 JSON 对象')
    return {refs}
  }
  if(path==='pack.mcmeta'||path.endsWith('/pack.mcmeta')){
    if(!Number.isInteger(obj.pack?.pack_format)||obj.pack?.description===undefined)
      report('pack_metadata','pack.mcmeta 缺少 pack.pack_format 或 pack.description')
    return {op:'pack',refs}
  }
  if(!asset)return {refs}
  if(leaf.startsWith('lang/')){
    for(const [key,value] of Object.entries(obj))if(typeof value!=='string')report('language_value','翻译值需要字符串',{pointer:'/'+pointerPart(key)})
  }
  if(leaf.startsWith('models/')){
    if(obj.parent!==undefined)ref(obj.parent,'models','.json','/parent')
    for(const [k,t] of Object.entries(obj.textures??{})){
      if(typeof t!=='string'||!t.startsWith('#'))ref(t,'textures','.png','/textures/'+pointerPart(k))
    }
    return {op:'model',refs}
  }
  if(leaf.startsWith('blockstates/')){
    function models(v,p){
      if(Array.isArray(v))return v.forEach((item,i)=>models(item,p+'/'+i))
      if(v?.model!==undefined)ref(v.model,'models','.json',p+'/model')
      else if(!v?.loader)report('missing_model','缺少 model',{pointer:p})
    }
    if(!obj.variants&&!obj.multipart&&!obj.loader)report('blockstate','方块状态缺少 variants 或 multipart')
    for(const [key,val] of Object.entries(obj.variants??{}))models(val,'/variants/'+pointerPart(key))
    if(Array.isArray(obj.multipart))obj.multipart.forEach((v,i)=>models(v?.apply,'/multipart/'+i+'/apply'))
    else if(obj.multipart!==undefined)report('bad_multipart','multipart 需要数组')
  }
  const recipe=asset.side==='server'&&leaf.match(/^recipes?\/(.+)\.json$/)
  if(recipe){
    if(typeof obj.type!=='string')report('recipe_type','缺少配方 type')
    return {op:'recipe',id:asset.ns+':'+recipe[1],refs}
  }
  if(leaf.startsWith('tags/')){
    if(!Array.isArray(obj.values))report('tag_values','标签的 values 必须是数组')
    return {op:'tag',refs}
  }
  return {refs}
}
