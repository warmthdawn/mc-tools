// Convert unambiguous SRG identifiers from the shared tree to official names.
// Platform-dependent behavior lives in host/neoforge/src. Never remap a user's
// plugin or ship the game, mapping files, or NeoForm cache in a distribution.
import {existsSync,mkdirSync,readdirSync,readFileSync,writeFileSync,unlinkSync} from 'node:fs'
import {join,basename} from 'node:path'
import {spawnSync} from 'node:child_process'
import {root,build,mappings,minecraftHome} from '../src/java/runtime.mjs'
import {cli,fail,parse} from '../src/common/cli.mjs'
import {recordBuild} from './release.mjs'

const host=join(root,'host'),neo=join(host,'neoforge')
const aliases={
  'net.minecraftforge.fml.':'net.neoforged.fml.',
  'net.minecraftforge.api.':'net.neoforged.api.',
  'net.minecraftforge.eventbus.':'net.neoforged.bus.',
  'net.minecraftforge.registries.ForgeRegistries':'net.minecraft.core.registries.BuiltInRegistries',
  'net.minecraftforge.event.TickEvent;':'net.neoforged.neoforge.client.event.RenderFrameEvent;',
  'net.minecraftforge.':'net.neoforged.neoforge.',
  '@Mod.EventBusSubscriber':'@net.neoforged.fml.common.EventBusSubscriber',
  'ForgeRegistries.ITEMS':'BuiltInRegistries.ITEM',
  'ForgeRegistries.ENTITY_TYPES':'BuiltInRegistries.ENTITY_TYPE',
  'ForgeRegistries.MENU_TYPES':'BuiltInRegistries.MENU',
  'ForgeRegistries.BLOCKS':'BuiltInRegistries.BLOCK',
  'ForgeRegistries.FLUIDS':'BuiltInRegistries.FLUID',
  'ForgeRegistries.BLOCK_ENTITY_TYPES':'BuiltInRegistries.BLOCK_ENTITY_TYPE',
  'BuiltInRegistries.FLUID.getValue(':'BuiltInRegistries.FLUID.get(',
  'BuiltInRegistries.ITEM.getValue(':'BuiltInRegistries.ITEM.get(',
  'ForgeCapabilities.ITEM_HANDLER':'Capabilities.ItemHandler.BLOCK',
  'ForgeCapabilities.FLUID_HANDLER':'Capabilities.FluidHandler.BLOCK',
  'ForgeCapabilities.ENERGY':'Capabilities.EnergyStorage.BLOCK',
  'common.capabilities.ForgeCapabilities':'capabilities.Capabilities',
  'ForgeHooksClient':'ClientHooks',
  'RenderGuiOverlayEvent':'RenderGuiLayerEvent',
  'event.getOverlay().id()':'event.getName()',
  'TickEvent.RenderTickEvent event) {\n        if (event.phase!=TickEvent.Phase.START) return;':'RenderFrameEvent.Pre event) {',
  'TickEvent.RenderTickEvent event) {\n        if (event.phase!=TickEvent.Phase.END) return;':'RenderFrameEvent.Post event) {'
}

export function generate(options){
  const names=new Map()
  for(const line of readFileSync(mappings(options,minecraftHome(options)),'utf8').split('\n')){
    const [kind,,named,,srg]=line.split('\t')
    if(kind!=='F'&&kind!=='M')continue
    if(names.has(srg)&&names.get(srg)!==named)names.set(srg,null)
    else names.set(srg,named)
  }
  const output=join(build,'neo-generated')
  mkdirSync(output,{recursive:true})
  const generated=new Set()
  const base=join(host,'src')
  for(const path of readdirSync(base,{recursive:true}).filter(p=>p.endsWith('.java'))){
    const name=basename(path)
    if(existsSync(join(neo,'src',name)))continue
    if(generated.has(name))fail('duplicate_source',name)
    generated.add(name)
    let text=readFileSync(join(base,path),'utf8').replace(/\b[mf]_\d+_\b/g,key=>{
      if(!names.get(key))fail('unmapped_member',name+' '+key)
      return names.get(key)
    })
    for(const [before,after] of Object.entries(aliases))text=text.replaceAll(before,after)
    const dest=join(output,name)
    if(!existsSync(dest)||text!==readFileSync(dest,'utf8'))writeFileSync(dest,text)
  }
  for(const name of readdirSync(output))if(name.endsWith('.java')&&!generated.has(name))unlinkSync(join(output,name))
}

if(import.meta.main)await cli('neoforge',args=>{
  const {values:o,positionals}=parse(args,['mc-home','mappings','gradle'],['offline','generate','test'])
  if(o.help){console.log('node scripts/neoforge.mjs [--mc-home FORGE_HOME | --mappings members.tsv] [--gradle PATH] [--offline] [--test]');return}
  if(positionals.length)fail('usage','不接受位置参数')
  generate(o)
  if(o.generate)return
  const child=spawnSync(o.gradle||process.env.GRADLE||'gradle',
    ['-p',neo,'--no-daemon',...(o.offline?['--offline']:[]),'jar',...(o.test?['-PbenchCheck','-PbenchNode='+process.execPath,'runData']:[])],
    {stdio:'inherit'})
  if(child.error)throw child.error
  if(child.status!==0)fail('neoforge_build_failed','NeoForge 1.21.1 构建失败')
  recordBuild('mcbench-neoforge-1.21.1.jar',{id:'mcbench',minecraft:'1.21.1',loader:'neoforge',
    loaderRange:'[21.1,21.2)',compiledAgainst:'21.1.251',requires:{neoforge:'[21.1,21.2)'}})
})
