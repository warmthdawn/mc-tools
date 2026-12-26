import { readFileSync, lstatSync } from 'node:fs'
import { resolve } from 'node:path'
import { archive, MiB } from '../rg/archive.mjs'
import { fail } from './cli.mjs'

/** Read exact nested members using the same addressing and limits as mcrg. */
export function readMember(path,base='.',limit=32*MiB) {
  const [first,...members]=path.split('!/')
  if(members.length>4 || members.some(s=>!s))fail('invalid_path','无效包内路径 '+path)
  let source=resolve(base,first)
  const info=lstatSync(source)
  if(!info.isFile())fail('regular_file_required','请选择普通文件 '+first)
  if(!members.length){
    if(info.size>limit)fail('file_limit','文件超过读取上限')
    return readFileSync(source)
  }
  for(const member of members){
    let data
    for(const entry of archive(source,issue=>{if(issue==='duplicate member '+member)fail('ambiguous_member',issue)})) {
      if(entry.name!==member)continue
      if(entry.size>limit)fail('file_limit','归档成员超过读取上限 '+entry.name)
      data=entry.read()
    }
    if(!data)fail('member_missing','未找到 '+member)
    source=data
  }
  return source
}
