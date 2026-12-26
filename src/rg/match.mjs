import { MiB } from './archive.mjs'
import { rg } from './sources.mjs'
import { execFile } from 'node:child_process'
import { mkdtempDisposableSync, writeFileSync } from 'node:fs'
import { basename, join } from 'node:path'
import { tmpdir } from 'node:os'

// A short-lived rg process handles a batch of virtual files. Every document
// ends on a line boundary. Multiline mode needs true file boundaries below.
const LF=Buffer.from('\n')
// Drain stdout and stderr while writing stdin. Blocking writes to a large
// input pipe can otherwise stall the producer and its child on macOS.
function runBatch(args,input) {
  return new Promise((resolve,reject)=>{
    const child=execFile('rg',['--no-config',...args],{
      maxBuffer:Math.max(64*MiB,input.length*4),encoding:'buffer',timeout:15000,windowsHide:true
    },(err,out,stderr)=>{
      if(err && err.code!==1)reject(new Error(err.killed?'rg 批次超时或超过缓冲区上限':stderr.toString().trim()||err.message))
      else resolve(out)
    })
    child.stdin.on('error',e=>{
      if(e.code!=='EPIPE'){child.kill();reject(e)}
    })
    child.stdin.end(input)
  })
}
const strip=s=>s.endsWith('\r')?s.slice(0,-1):s
function crop(text,bytes,max){
  if(!max || text.length<=max)return text
  const chars=Buffer.from(text).subarray(0,Math.max(0,bytes-1)).toString().length
  const from=Math.max(0,Math.min(chars-Math.floor(max/3),text.length-max))
  return (from?'…':'')+text.slice(from,from+max)+(from+max<text.length?'…':'')
}
function *batches(documents) {
  let parts=[],docs=[],n=0
  const drain=()=>{
    const batch={input:Buffer.concat(parts,n),docs}
    parts=[];docs=[];n=0
    return batch
  }
  for (const d of documents){
    if(docs.length && (n+d.data.length>4*MiB || docs.length>=8192)) yield drain()
    d.base=n
    parts.push(d.data)
    n+=d.data.length
    if(d.data.length && d.data.at(-1)!==10) {parts.push(LF);n++}
    docs.push(d)
  }
  if(docs.length)yield drain()
}
// Single-line results use compact rg offsets into the batch. Empty files are
// retained in docs for negative queries but consume no bytes or synthetic lines.
function* single(data,{input,docs},invert){
  let index=0,line=1,pos=0
  for(let i=0,j;i<data.length;i=j+1){
    j=data.indexOf(10,i)
    if(j<0)j=data.length
    const colon=data.indexOf(58,i)
    const offsetFrom=invert?i:colon+1
    const offsetEnd=data.indexOf(58,offsetFrom)
    const col=invert?null:Number(data.toString('ascii',i,colon))
    const at=Number(data.toString('ascii',offsetFrom,offsetEnd))
    if(colon<0 || offsetEnd<0 || offsetEnd>=j || !Number.isInteger(at) || at<0 || at>=input.length)
      throw Error('无法解析 rg 返回的位置')
    while(index+1<docs.length && at>=docs[index+1].base){
      index++
      line=1
      pos=docs[index].base
    }
    while(pos<at)if(input[pos++]===10)line++
    yield {index,line,col,offset:at-docs[index].base,text:strip(data.toString('utf8',offsetEnd+1,j))}
  }
}

// Let rg enforce file boundaries even for dotall, lookarounds, and \A or \z.
// Use generated names only. Archive paths never become filesystem paths.
async function multiline(args,docs){
  if(docs.some(d=>d.rows))throw Error('-U 不跨越投影记录，请使用原始文本')
  if(docs.length===1)return runBatch([...args,'-'],docs[0].data)
  const dir=mkdtempDisposableSync(join(tmpdir(),'mcrg-'))
  try{
    for(const [i,d] of docs.entries())writeFileSync(join(dir.path,String(i).padStart(6,'0')),d.data,{mode:0o600})
    return await runBatch([...args,'--sort','path','--no-ignore','--',dir.path],Buffer.alloc(0))
  }finally{dir.remove()}
}
const jsonText=v=>v.text??Buffer.from(v.bytes,'base64').toString()
function* multiHits(data,docs,each){
  for(const raw of data.toString().split('\n')){
    if(!raw)continue
    const {type,data:row}=JSON.parse(raw)
    if(type!=='match')continue
    const index=docs.length===1?0:Number(basename(jsonText(row.path)))
    if(!docs[index])throw Error('无法对应 rg 的多行结果')
    const text=jsonText(row.lines)
    if(each){
      const bytes=Buffer.from(text)
      let line=row.line_number,start=0,pos=0
      for(const match of row.submatches){
        while(pos<match.start)if(bytes[pos++]===10){line++;start=pos}
        const value=jsonText(match.match)
        yield {index,line,col:match.start-start+1,offset:row.absolute_offset+match.start,
          text:value,endLine:line+(value.match(/\n(?!$)/g)?.length??0)}
      }
    }else{
      const value=text.replace(/\r?\n$/,'')
      yield {index,line:row.line_number,col:row.submatches.length?row.submatches[0].start+1:null,
        offset:row.absolute_offset,text:value,endLine:row.line_number+(value.match(/\n/g)?.length??0)}
    }
  }
}

// A projection without an additional regex already consists of the matches.
// An empty rg pattern would count every byte with -o or --count-matches.
function* projected(docs){
  for(const [index,doc] of docs.entries()){
    for(const [i,row] of doc.rows.entries()){
      const text=row.text.replace(/[\r\n]/g,c=>c==='\n'?'\\n':'\\r')
      yield {index,line:i+1,col:1,text}
    }
  }
}

export function matcher(o,state,collect) {
  const args=['--text','--no-encoding','--crlf','--color=never']
  const each=o['only-matching']||o['count-matches']
  if(o.multiline)args.push('--multiline','--json','--line-number')
  else{
    args.push('--no-heading','--no-filename','--no-line-number','--byte-offset')
    if(!o['invert-match'])args.push('--column')
    if(each)args.push('--only-matching')
  }
  for(const key of ['fixed-strings','ignore-case','case-sensitive','smart-case','word-regexp','line-regexp','pcre2','invert-match','multiline-dotall'])
    if(o[key])args.push('--'+key)
  for(const file of o.file||[])args.push('-f',file)
  for(const pattern of o.patterns)args.push('-e',pattern)
  // Validate first, even when a file glob selects nothing.
  if(!o.projected)rg([...args,'-'],Buffer.alloc(0))
  const end=o.null?'\0':'\n'
  const {before,after}=o
  function output(doc,{line,text,col,offset,endLine},context=false) {
    const entry=doc.rows?.[line-1],loc=entry?.loc
    const path=doc.path+(loc?'#'+loc.replace(/[\x00-\x1f\x7f]/g,c=>'\\u'+c.charCodeAt(0).toString(16).padStart(4,'0')):'')
    const showLine=!doc.rows && !o['no-line-number']
    if(o.trim)text=text.trimStart()
    if(o.json)state.write(JSON.stringify({path:doc.path,source:doc.source,kind:context?'context':'match',
      line:doc.rows?null:line,column:col||undefined,location:loc,record:entry?.record,
      offset:o['byte-offset']?offset:undefined,endLine:endLine>line?endLine:undefined,
      meta:doc.meta,text})+'\n')
    else {
      const sep=context?'-':':'
      const prefix=o['no-filename']?'':path+sep
      const suffix=entry?.suffix && !o['only-matching']?'  '+entry.suffix:''
      const position=o['byte-offset']&&offset!==undefined?offset+sep:''
      state.write(prefix+(showLine?line+sep:'')+(o.column && col?col+sep:'')+position+crop(text+suffix,col||1,o.maxColumns)+'\n')
    }
  }
  const negative=o['files-without-match']
  const count=o.count||o['count-matches']
  const once=o['files-with-matches']||negative||o.ids||o['group-by']
  function emit(doc,hits){
    if(negative?hits.length:!hits.length&&!o['include-zero'])return
    if(negative)state.matches++
    if(negative||hits.length)state.matchedFiles++
    if(o.quiet||collect(doc))return
    if(once||count){
      state.write(o.json?JSON.stringify({path:doc.path,source:doc.source,kind:count?'count':'file',
        count:count?hits.length:undefined})+'\n':doc.path+(count?':'+hits.length:'')+end)
      return
    }
    let lines,until=0
    if(before||after){
      lines=doc.data.toString().split('\n')
      if(lines.at(-1)==='')lines.pop()
    }
    for(let k=0;k<hits.length;k++){
      const {line,endLine=line}=hits[k]
      if(lines){
        const start=Math.max(1,line-before)
        if(until && start>until+1 && !o.json)state.write('--\n')
        for(let j=Math.max(start,until+1);j<line;j++)output(doc,{line:j,text:strip(lines[j-1])},true)
      }
      output(doc,hits[k])
      if(lines){
        until=Math.min(endLine+after,lines.length,(hits[k+1]?.line??Infinity)-1)
        for(let j=endLine+1;j<=until;j++)output(doc,{line:j,text:strip(lines[j-1])},true)
      }
    }
  }
  return async function search(documents) {
    for(const batch of batches(documents)){
      const {input,docs}=batch
      const results=o.projected?projected(docs):o.multiline?multiHits(await multiline(args,docs),docs,each)
        :single(await runBatch([...args,'-'],input),batch,o['invert-match'])
      let index=0,hits=[],last=-1,fileCount=0
      function flush(){
        emit(docs[index++],hits)
        hits=[];last=-1;fileCount=0
        if(state.matches>=o.limit || o.quiet&&state.matches){state.limited=true;return true}
      }
      for(const hit of results){
        while(index<hit.index)if(flush())return
        if(once&&hits.length)continue
        if(hit.line!==last){last=hit.line;fileCount++}
        if(fileCount>o.maxCount){state.limited=true;continue}
        hits.push(hit)
        if(!negative){
          state.matches++
          if(o.quiet||state.matches>=o.limit){flush();return}
        }
      }
      while(index<docs.length)if(flush())return
    }
  }
}
