// Read the central directory once. Resolve entries lazily, never extract a path.
import { closeSync, fstatSync, openSync, readSync } from 'node:fs'
import { crc32, inflateRawSync } from 'node:zlib'
import { isUtf8 } from 'node:buffer'

export const MiB=1024*1024
const MAX_DIRECTORY=64*MiB, MAX_ENTRIES=500000
function ensure(ok,why) { if (!ok) throw Error('ZIP '+why) }
function safe(n) {
  ensure(n<=BigInt(Number.MAX_SAFE_INTEGER),'offset exceeds safe range')
  return Number(n)
}
function reader(source) {
  if (Buffer.isBuffer(source)) return {
    size:source.length, read:(off,n)=>source.subarray(off,off+n),close(){}
  }
  const fd=openSync(source,'r')
  try {
    return {size:fstatSync(fd).size,close:()=>closeSync(fd),read(off,n) {
      const b=Buffer.allocUnsafe(n)
      let done=0
      while(done<n){
        const r=readSync(fd,b,done,n-done,off+done)
        ensure(r>0,'unexpected EOF')
        done+=r
      }
      return b
    }}
  } catch(e) {closeSync(fd);throw e}
}
function directory(file) {
  const size=file.size,n=Math.min(size,65535+22),b=file.read(size-n,n)
  let i=b.length-22
  for(;i>=0;i--) if (b.readUInt32LE(i)===0x06054b50 && i+22+b.readUInt16LE(i+20)===n) break
  ensure(i>=0,'missing central directory')
  ensure(!b.readUInt32LE(i+4),'multi-disk archive unsupported')
  let count=b.readUInt16LE(i+10),length=b.readUInt32LE(i+12),start=b.readUInt32LE(i+16)
  const end=size-n+i
  const locator=end>=20?file.read(end-20,20):null
  if (locator?.readUInt32LE(0)===0x07064b50) {
    const off=safe(locator.readBigUInt64LE(8))
    ensure(off+56<=end && locator.readUInt32LE(16)===1,'invalid ZIP64 locator')
    const h=file.read(off,56)
    ensure(h.readUInt32LE(0)===0x06064b50 && h.readBigUInt64LE(16)===0n,'invalid ZIP64 directory')
    count=safe(h.readBigUInt64LE(32))
    length=safe(h.readBigUInt64LE(40))
    start=safe(h.readBigUInt64LE(48))
  }
  ensure(length<=MAX_DIRECTORY && count<=MAX_ENTRIES && count*46<=length && start+length<=end,'invalid or oversized directory')
  return {data:file.read(start,length),start,count}
}
function wide(entry,extra) {
  for(let i=0;i+4<=extra.length;) {
    const tag=extra.readUInt16LE(i),size=extra.readUInt16LE(i+2)
    i+=4
    if(tag===1){
      const end=i+size
      for(const k of ['size','packed','offset']) if(entry[k]===0xffffffff){
        ensure(i+8<=end && i+8<=extra.length,'invalid ZIP64 field')
        entry[k]=safe(extra.readBigUInt64LE(i))
        i+=8
      }
      return
    }
    i+=size
  }
  throw Error('ZIP missing ZIP64 field')
}

function content(file,entry,end) {
  const {offset,packed,size,method,name,crc}=entry
  ensure(!(entry.flags & 1),'encrypted member')
  ensure(offset+30<=end && packed<=64*MiB,'invalid or oversized compressed member')
  const header=file.read(offset,30)
  ensure(header.readUInt32LE(0)===0x04034b50 && header.readUInt16LE(8)===method,'invalid local header')
  const n=header.readUInt16LE(26)
  const start=offset+30+n+header.readUInt16LE(28)
  ensure(start+packed<=end && file.read(offset+30,n).equals(Buffer.from(name)),'inconsistent entry')
  ensure(method===0 || method===8,'compression method '+method+' unsupported')
  const data=file.read(start,packed)
  const raw=method===0?data:inflateRawSync(data,{maxOutputLength:Math.max(size,1)})
  ensure(raw.length===size && crc32(raw)===crc,'size or CRC mismatch')
  return raw
}

// read() is valid while the iterator is open. Duplicate names are reported,
// since the same printed location would otherwise refer to two different entries.
export function* archive(source,warn) {
  const file=reader(source)
  try {
    const {data:b,start,count}=directory(file)
    const seen=new Set()
    for(let i=0,k=0;k<count;k++) {
      ensure(i+46<=b.length && b.readUInt32LE(i)===0x02014b50,'corrupt entry')
      const a=i+46,z=a+b.readUInt16LE(i+28),e=z+b.readUInt16LE(i+30)
      const next=e+b.readUInt16LE(i+32)
      ensure(next<=b.length,'truncated entry')
      const key=b.subarray(a,z)
      const entry={name:key.toString(),flags:b.readUInt16LE(i+8),method:b.readUInt16LE(i+10),
        crc:b.readUInt32LE(i+16),packed:b.readUInt32LE(i+20),size:b.readUInt32LE(i+24),offset:b.readUInt32LE(i+42)}
      if(entry.size===0xffffffff || entry.packed===0xffffffff || entry.offset===0xffffffff) wide(entry,b.subarray(z,e))
      i=next
      const {name}=entry
      if(name.endsWith('/')) continue
      if(!name || !isUtf8(key) || /[\\\x00-\x1f\x7f]|!\/|(^|\/)\.\.?(\/|$)|^\/|\/\//.test(name)){
        warn('unaddressable member '+JSON.stringify(name)); continue
      }
      if(seen.has(name)) {warn('duplicate member '+name);continue}
      seen.add(name)
      yield {name,size:entry.size,read:()=>content(file,entry,start)}
    }
  } finally {file.close()}
}
