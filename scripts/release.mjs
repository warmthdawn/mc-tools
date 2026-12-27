// Build receipts keep locally cached binaries from silently entering a newer release.
import {createHash} from 'node:crypto'
import {existsSync, lstatSync, mkdirSync, readdirSync, readFileSync, writeFileSync, renameSync} from 'node:fs'
import {join,resolve} from 'node:path'
import {cli,fail,parse} from '../src/common/cli.mjs'
import {pythonExecutable} from '../src/common/python.mjs'
import {root,build,artifacts,execute} from '../src/java/runtime.mjs'
import pkg from '../package.json' with {type:'json'}
import extensions from '../host/extensions/catalog.json' with {type:'json'}

const jars=['mcbench.jar','mcbench-neoforge-1.21.1.jar','mcbench-input.jar','mcbench-device.jar',
  'mcbench-plugins.jar',...Object.keys(extensions).map(k=>'mcbench-'+k+'.jar')].sort()
const sha=data=>createHash('sha256').update(data).digest('hex')
const read=name=>readFileSync(join(root,name))
const json=data=>JSON.stringify(data,null,2)+'\n'
function inputs(){
  const files=['package.json','scripts/host.mjs','scripts/neoforge.mjs','src/java/runtime.mjs',
    ...readdirSync(join(root,'host'),{recursive:true})
      .filter(path=>!/(^|\/)(\.gradle|test)(\/|$)/.test(path)&&/\.(java|toml|json|gradle|MF|txt)$/.test(path))
      .map(path=>'host/'+path)]
  return sha(JSON.stringify(files.sort().map(f=>[f,sha(read(f))])))
}
const receipt=file=>join(build,'.receipts',file+'.json')
export function recordBuild(file,metadata={}){
  if(!jars.includes(file))fail('unknown_artifact',file)
  const entry={...metadata,version:pkg.version,sources:inputs(),sha256:sha(read('build/'+file))}
  mkdirSync(join(build,'.receipts'),{recursive:true})
  writeFileSync(receipt(file),json(entry))
}
export function builtArtifacts(){
  const expected=inputs(), entries={}
  for(const file of jars){
    if(!existsSync(receipt(file))||!existsSync(join(build,file)))fail('missing_build','需要重新构建 '+file)
    const m=JSON.parse(readFileSync(receipt(file)))
    if(m.version!==pkg.version||m.sources!==expected||m.sha256!==sha(read('build/'+file)))
      fail('stale_build','构建输入或文件摘要已改变，请重新构建 '+file)
    entries[file]=m
  }
  return entries
}
function file(name,mode){
  if(!name||name.startsWith('/')||name.split('/').some(p=>!p||p==='.'||p==='..')||name.includes('\\'))
    fail('invalid_path',name)
  const info=lstatSync(join(root,name))
  if(!info.isFile() || info.size>16*1024*1024)fail('invalid_release_file',name)
  return {mode,bytes:info.size,sha256:sha(read(name))}
}
function git(...args){return execute('git',args,{cwd:root})}
function tracked(){
  if(git('status','--porcelain','--untracked-files=no').trim())fail('dirty_sources','请先提交待发布改动')
  const files={}
  // Keep build tools, Host sources and test fixtures in the source distribution.
  const paths=['package.json','README.md','CHANGELOG.md','NOTICE.md',
    'bin','src','sdk','examples','docs','.agents/skills/minecraft-modpack',
    'scripts/deps.mjs','scripts/release.mjs','host/extensions/catalog.json',
    'host/extensions/*/check.mjs','host/resources/META-INF/mods.toml',
    'host/neoforge/resources/META-INF/neoforge.mods.toml']
  for(const row of git('ls-files','--stage','-z','--',...paths).split('\0').filter(Boolean)){
    const [header,name]=row.split('\t'),mode=header.split(' ')[0]
    if(!['100644','100755'].includes(mode)||/(^|\/)(?:\.mcbench|\.env|\.cache|node_modules|\.gradle)(?:\/|$)|\.(?:jar|log|class|zip|dat|key|pem|pyc)$/i.test(name))
      fail('unexpected_release_file',name)
    files[name]=file(name,mode==='100755'?0o755:0o644)
  }
  for(const path of Object.values(pkg.bin))if(files[path]?.mode!==0o755)fail('executable_missing',path)
  for(const name of jars)files['build/'+name]=file('build/'+name,0o644)
  return files
}
export function verify(manifest){
  if(manifest.schema!=='mc-tools/release/1'||manifest.version!==pkg.version||!manifest.files)
    fail('invalid_manifest','清单与工具版本不符')
  for(const f of [...Object.values(pkg.bin),...jars.map(j=>'build/'+j),'package.json','README.md','src/plugins/runtime.mjs']){
    if(!manifest.files[f])fail('missing_manifest_entry',f)
  }
  for(const [name,entry] of Object.entries(manifest.files)){
    const result=file(name,entry.mode)
    if(result.sha256!==entry.sha256||result.bytes!==entry.bytes)fail('digest_mismatch',name)
    if(entry.mode===0o755&&!(lstatSync(join(root,name)).mode&0o111))fail('executable_missing',name)
  }
  return {ok:true,version:pkg.version,revision:manifest.revision,files:Object.keys(manifest.files).length}
}

// Python's standard library writes a deterministic ZIP, including executable bits.
const zip=String.raw`
import sys, json, zipfile, stat, hashlib, io, tomllib
from pathlib import Path
spec=sys.stdin.buffer.read()
manifest=json.loads(spec)
folder, out, package_json=sys.argv[1:]
def add(path, data, mode):
    info=zipfile.ZipInfo(folder+'/'+path,(2026,1,1,0,0,0))
    info.create_system=3
    info.external_attr=(stat.S_IFREG | mode) << 16
    z.writestr(info,data,compress_type=zipfile.ZIP_DEFLATED,compresslevel=9)
with zipfile.ZipFile(out,'w') as z:
    for path, item in sorted(manifest['files'].items()):
        data=package_json.encode('utf-8') if path=='package.json' else Path(path).read_bytes()
        if hashlib.sha256(data).hexdigest()!=item['sha256']:
            raise RuntimeError('changed during release '+path)
        if path.endswith('.jar'):
            with zipfile.ZipFile(io.BytesIO(data)) as jar:
                names=jar.namelist()
                if jar.testzip() or any(n.endswith('.jar') or (n.endswith('.class') and not n.startswith('dev/mcbench')) or 'NeoSmoke' in n for n in names):
                    raise RuntimeError('unexpected JAR payload '+path)
                decl=manifest['builds'][Path(path).name]
                if 'minecraft' in decl:
                    filename='META-INF/'+('neoforge.' if decl['loader']=='neoforge' else '')+'mods.toml'
                    meta=tomllib.loads(jar.read(filename).decode())
                    mod,=meta['mods']
                    if mod['version']!=manifest['version'] or mod['modId']!=decl['id']:
                        raise RuntimeError('invalid mod version or ID '+path)
                    deps={r['modId']:r['versionRange'] for r in meta['dependencies'][mod['modId']]}
                    if deps.get('minecraft')!='['+decl['minecraft']+']' or any(deps.get(k)!=v for k,v in decl.get('requires',{}).items()):
                        raise RuntimeError('inconsistent dependencies '+path)
                    if mod['modId']=='mcbench':
                        loader_range=meta['loaderVersion'] if decl['loader']=='forge' else deps['neoforge']
                        if loader_range!=decl['loaderRange']:
                            raise RuntimeError('inconsistent loader version '+path)
                        for required in ('dev/mcbench/Workbench.class','dev/mcbenchbridge/NodeWorker.class','mcbench.mixins.json'):
                            jar.getinfo(required)
                    elif deps.get('mcbench')!='['+manifest['version']+']':
                        raise RuntimeError('inconsistent Host dependency '+path)
        add(path,data,item['mode'])
    add('release.json',spec,0o644)
`

if(import.meta.main)await cli('release',args=>{
  const {values:o,positionals}=parse(args,['out'],['verify'])
  if(o.help){console.log('node scripts/release.mjs '+(existsSync(join(root,'release.json'))?'--verify':'--out DIR'));return}
  if(positionals.length||o.out&&o.verify)fail('usage','请使用 --out DIR 或 --verify')
  if(o.verify){console.log(JSON.stringify(verify(JSON.parse(read('release.json')))));return}
  const out=resolve(o.out||join(build,'dist')),base=pkg.name+'-'+pkg.version
  const manifest={schema:'mc-tools/release/1',name:pkg.name,version:pkg.version,revision:git('rev-parse','HEAD').trim(),
    node:pkg.engines.node,python:'>=3.11',pluginApi:1,commands:Object.keys(pkg.bin),builds:builtArtifacts(),
    optionalDependencies:Object.values(artifacts).map(([group,name,version,sha256])=>({group,name,version,sha256})),
    files:tracked()}
  const result=verify(manifest)
  // npm test belongs to the checkout. Its runner is not part of the installed CLI.
  const meta=json({...pkg,scripts:undefined})
  manifest.files['package.json']={mode:0o644,bytes:Buffer.byteLength(meta),sha256:sha(meta)}
  const path=join(out,base+'.zip'),part=path+'.part-'+process.pid
  mkdirSync(out,{recursive:true})
  execute(pythonExecutable(),['-EBs','-c',zip,base,part,meta],{input:json(manifest),cwd:root})
  const sha256=sha(readFileSync(part))
  renameSync(part,path)
  writeFileSync(path+'.sha256',sha256+'  '+base+'.zip\n')
  writeFileSync(join(out,base+'.json'),json(manifest))
  console.log(JSON.stringify({...result,path,sha256}))
})
