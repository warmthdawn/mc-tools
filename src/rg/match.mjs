import { MiB } from './archive.mjs'
import { rg } from './sources.mjs'
import { execFile } from 'node:child_process'

// A short-lived rg process handles a batch of virtual files. Every document
// ends on a line boundary. Multi-line mode is deliberately not forwarded.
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
    if(!d.data.length)continue
    if(n && (n+d.data.length>4*MiB || docs.length>=8192)) yield drain()
    d.base=n
    parts.push(d.data)
    n+=d.data.length
    if(d.data.at(-1)!==10) {parts.push(LF);n++}
    docs.push(d)
  }
  if(n)yield drain()
}
export function matcher(o,state) {
  const args=['--text','--no-encoding','--crlf','--no-heading','--no-filename','--no-line-number','--byte-offset','--color=never']
  if(!o['invert-match']) args.push('--column')
  for(const key of ['fixed-strings','ignore-case','case-sensitive','smart-case','word-regexp','line-regexp','pcre2','only-matching','invert-match'])
    if(o[key])args.push('--'+key)
  for(const pattern of o.patterns)args.push('-e',pattern)
  args.push('-')
  // Validate first, even when a file glob selects nothing.
  rg(args,Buffer.alloc(0))
  const end=o.null?'\0':'\n'
  const {before,after}=o
  function output(doc,line,text,col,context=false) {
    const entry=doc.rows?.[line-1],loc=entry?.loc
    const path=doc.path+(loc?'#'+loc:'')
    const showLine=!doc.rows && !o['no-line-number']
    if(o.json)state.write(JSON.stringify({path:doc.path,source:doc.source,kind:context?'context':'match',
      line:doc.rows?null:line,column:col||undefined,location:loc,record:entry?.record,
      meta:doc.meta,text})+'\n')
    else {
      const sep=context?'-':':'
      const prefix=o['no-filename']?'':path+sep
      const suffix=entry?.suffix && !o['only-matching']?'  '+entry.suffix:''
      state.write(prefix+(showLine?line+sep:'')+(o.column && col?col+sep:'')+crop(text+suffix,col||1,o.maxColumns)+'\n')
    }
  }
  function emit(doc,hits){
    if(!hits.length)return
    state.matchedFiles++
    if(o['files-with-matches'] || o.count) {
      const count=o.count?hits.length:undefined
      state.write(o.json?JSON.stringify({path:doc.path,source:doc.source,kind:o.count?'count':'file',count})+'\n':
        doc.path+(o.count?':'+count:'')+end)
      return
    }
    let lines,until=0
    if(before||after){
      lines=doc.data.toString().split('\n')
      if(lines.at(-1)==='')lines.pop()
    }
    for(let k=0;k<hits.length;k++){
      const {line,col,text}=hits[k]
      if(lines){
        const start=Math.max(1,line-before)
        if(until && start>until+1 && !o.json)state.write('--\n')
        for(let j=Math.max(start,until+1);j<line;j++)output(doc,j,strip(lines[j-1]),null,true)
      }
      output(doc,line,text,col)
      if(lines) {
        until=Math.min(line+after,lines.length,(hits[k+1]?.line??Infinity)-1)
        for(let j=line+1;j<=until;j++)output(doc,j,strip(lines[j-1]),null,true)
      }
    }
  }
  return async function search(documents) {
    for(const {input,docs} of batches(documents)){
      const data=await runBatch(args,input)
      let docIndex=0,doc=docs[0],line=1,pos=doc.base,hits=[],last=-1,fileCount=0
      for(let i=0,j;i<data.length;i=j+1) {
        j=data.indexOf(10,i)
        if(j<0)j=data.length
        const colon=data.indexOf(58,i)
        const offsetFrom=o['invert-match']?i:colon+1
        const offsetEnd=data.indexOf(58,offsetFrom)
        const col=o['invert-match']?null:Number(data.toString('ascii',i,colon))
        const offset=Number(data.toString('ascii',offsetFrom,offsetEnd))
        if(colon<0 || offsetEnd<0 || offsetEnd>=j || !Number.isInteger(offset) || offset<0 || offset>=input.length)
          throw Error('无法解析 rg 返回的位置')
        while(docIndex+1<docs.length && offset>=docs[docIndex+1].base) {
          emit(doc,hits)
          doc=docs[++docIndex];line=1;pos=doc.base;hits=[];last=-1;fileCount=0
        }
        if(o['files-with-matches'] && hits.length)continue
        while(pos<offset) { if(input[pos]===10)line++;pos++ }
        if(line!==last) {last=line;fileCount++}
        if(fileCount>o.maxCount){state.limited=true;continue}
        state.matches++
        if(o.quiet){state.limited=true;return}
        hits.push({line,col,text:strip(data.toString('utf8',offsetEnd+1,j))})
        if(state.matches>=o.limit){state.limited=true;emit(doc,hits);return}
      }
      emit(doc,hits)
    }
  }
}
