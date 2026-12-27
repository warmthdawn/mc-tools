export type Data = Record<string, unknown>
type Async<T=Data> = Promise<T>
type Id = { id: string }
type Directory = {directory?: string}
type Network = {offline?: boolean, fresh?: boolean}
type SetOf<T> = T | readonly T[]
type Target = {mc?: string, loader?: string, loaderVersion?: string, side?: 'client'|'server'}
type InstanceTarget = {mc:string|null,loader:string|null,loaderVersion:string|null,side:'client'|'server',evidence:Data[]}
type Selection = Directory & Network & Target & {from?:string}
type GetPlan = Selection & {optional?:boolean, channel?:'release'|'beta'|'alpha'}
type Plan = Data & {plan:string, status:'review'|'ready'|'applied'|'unchanged', files:Data[], notices:Data[], applied:boolean}
export const mcget: {
  info(spec:string,options?:Network & {limit?:number}):Async
  match(jar:string,options:Network & {source:'mr'|'cf'}):Async
  search(text:string,options?:Directory & Network & Target & {limit?:number, source?:'mr'|'cf'|'mcmod',kind?:string}):Async<Data & {matches:Data[]}>
  versions(project:string,options?:Directory & Network & Target & {limit?:number}):Async
  plan(specs:SetOf<string>,options?:GetPlan):Async<Plan>
  add(specs:SetOf<string>,options?:GetPlan):Async<Plan>
  show(plan:string,options?:{notices?:boolean}):Async
  why(plan:string,selector:string):Async
  apply(plan:string,options?:Directory):Async
}

type ProcessRef = Directory & {runId:string}
type Launch = Directory & {java?:string, memory?:string, minMemory?:string, jvm?:SetOf<string>, gameArg?:SetOf<string>, ignoreSaved?:boolean, bench?:boolean, plugins?:boolean|string,startupPlugins?:boolean}
type Client = Launch & {root?:string, version?:string, resolution?:string, join?:string, joinLocal?:string, serverRunId?:string, world?:string, virtual?:boolean}
type Server = Launch & {jar?:string, argsFile?:string, port?:number, world?:string, safeMode?:boolean}
type RunDiagnostic = {scope:'run'|'local-files',mode:'errors'|'full',complete:boolean,issues:Data[],
  sources:Array<{source:string,startByte:number,lines:number,mayIncludeEarlier?:boolean,blocks?:{line:number,text:string,repeats?:[line:number,stamp:string][]}[],
    file?:string,bytes?:number,inline?:false,firstLine?:number}>}
type Run = Data & {diagnostic?:RunDiagnostic,runId:string, session:string|null, status:string, directory:string, hostReady:boolean}
export interface ClientAuth {auth:{name:string,uuid:string,accessToken:string,clientId?:string,xuid?:string}}
interface Lifecycle<T,Credentials={}> {
  plan(options?:T & {save?:boolean,details?:boolean,check?:boolean}):Async
  start(options:T & Credentials & {wait?:number}):Async<Run>
  restart(options:ProcessRef & T & Credentials & {wait?:number,timeout?:number}):Async<Run>
  status(options?:Directory & {runId?:string}):Async<Run>
  wait(options?:Directory & {runId?:string,timeout?:number}):Async<Run>
  stop(options:ProcessRef & {timeout?:number}):Async<Run>
}
type ModView = Directory & Target & {details?:boolean,limit?:number,offset?:number}
type ModPage<T> = Data & {resolved?:{id:string,aliasOf:string,file:string},target:InstanceTarget,archives:number,disabled:number,rows:T[],total:number,
  nextOffset:number|null,issues:Data[],coverage:'direct'|'partial'}
type ModSource = {aliasOf?:string,file?:string,version:string|null,bundled?:boolean,via?:string}
type ModEdge = {from:string,to:string,kind:string,range:string|string[],rawRange?:string,rangeKind?:string,status:string,
  found?:ModSource[],file?:string,depth?:number,terminal?:string,reason?:string}
type LocalMod = {file:string,ids:Record<string,string|null>,disabled?:boolean,side?:string,
  aliases?:string[],bundlePaths?:Record<string,string>,bundled?:Record<string,string|null>,names?:Record<string,string|null>,format?:string}
export const mcenv: {
  inspect(options?:Directory & Target & {from?:string}):Async<Data & {target:InstanceTarget,directory:string,
    manifest?:{name?:string|null,version?:string|null,files:number}}>
  mods(options:Directory & {jar:string}):Async<Data & {sha512:string,file:string,declarations:Data[],links:Data[],issues:Data[]}>
  mods(options:ModView & {diff:string,topLevel?:boolean,id?:SetOf<string>,text?:string}):Async<ModPage<{id:string,before:ModSource[],after:ModSource[]}>>
  mods(options:ModView & {optional?:boolean,issues:true,id?:SetOf<string>,text?:string}):Async<ModPage<ModEdge|{id:string,status:'duplicate',found:ModSource[]}> & {
    dependencyCheck:{status:'findings'|'unverified'|'clear',counts:Record<string,number>,metadataIssues:number}}>
  mods(options:ModView & {optional?:boolean,tree?:boolean} & ({deps:string}|{why:string})):Async<ModPage<ModEdge>>
  mods(options?:ModView & {all?:boolean,id?:SetOf<string>,text?:string}):Async<ModPage<LocalMod>>
  diagnose(options?:Directory & {runId?:string,local?:boolean,source?:string,full?:boolean}):Async<{
    directory:string,runId:string|null,status:string|null,diagnostic:RunDiagnostic}>
  list(options?:{all?:boolean}):Async<{runs:Run[]}>
  session(options?:Directory & {runId?:string}):Async<ProcessRef & {session:string, pid:number}>
  host(options?:Directory & {install?:boolean,upgrade?:boolean,rollback?:boolean,uninstall?:boolean,extension?:SetOf<string>}):Async<Data & {
    target:InstanceTarget, supported:boolean|null, loaderRange:string|null,
    extensionTargets?:Record<string,{minecraft:string,loader:string,side:string,targetMatches:boolean|null,version:string|null,
      mods:Record<string,{requires:string|null,found:(string|null)[],status:string}>}>}>
  client:Lifecycle<Client,ClientAuth> & {
    init(options:Directory & {from?:string,root?:string,version?:string,mc?:string,copy?:SetOf<string>,offline?:boolean}):Async
  }
  server:Lifecycle<Server> & {
    install(options:Directory & Target & {from?:string,java?:string,offline?:boolean}):Async
    init(options?:Server):Async
    config(options?:Directory & {set?:SetOf<string>,apply?:boolean}):Async
    command(line:string,options:ProcessRef):Async
  }
}

export interface Search {
  pack?:string, paths?:SetOf<string>, pattern?:SetOf<string>, glob?:SetOf<string>, type?:SetOf<string>, typeNot?:SetOf<string>
  id?:string, ref?:SetOf<string>, input?:string, output?:string, recipeType?:string, field?:SetOf<string>, files?:boolean, nested?:boolean
  file?:SetOf<string>, iglob?:SetOf<string>,globNot?:SetOf<string>,globCaseInsensitive?:boolean
  multiline?:boolean,multilineDotall?:boolean,trim?:boolean,byteOffset?:boolean,maxDepth?:number,maxFilesize?:number|string
  ids?:boolean,groupBy?:'type'|'namespace'|'archive',filesWithoutMatch?:boolean,countMatches?:boolean,includeZero?:boolean
  limit?:number, context?:number, maxCount?:number, maxColumns?:number, column?:boolean, beforeContext?:number, afterContext?:number
  ignoreCase?:boolean, smartCase?:boolean, wordRegexp?:boolean, fixedStrings?:boolean, caseSensitive?:boolean, lineRegexp?:boolean
  invertMatch?:boolean, onlyMatching?:boolean, filesWithMatches?:boolean, count?:boolean, pcre2?:boolean, hidden?:boolean, noIgnore?:boolean
}
export type Match = Data & {path:string,kind:string,line?:number|null,endLine?:number,column?:number,offset?:number,id?:string,count?:number,text?:string,location?:string,record?:Data|unknown[]|string|number|boolean|null,resource?:Data}
type ReferenceMatch=Match & {location:string,record:{ref:string,part:'key'|'value',id?:string,role?:'input'|'output'|'type'|'unknown',
  count?:number|string,amount?:number|string,chance?:number|string}}
type Results<T> = {rows:T[],code:number,complete:boolean,limited:boolean,errors:number,issues:string[],ms:number,
  documents:number,archives:number,bytes:number,nested:number,binary:number,
  matches:number,matchedFiles:number,scope?:string,groups?:number,scanComplete?:boolean,unresolved?:number,
  examples?:{path:string,id:string,role:'input'|'output',ref:string,location:string,part:'key'|'value'}[]}
export const mcrg:{
  search(options:Search & {groupBy:'type'|'namespace'|'archive'}):Async<Results<{kind:'group',by:string,key:string,count:number,complete:boolean}>>
  search(options:Search & {ids:true}):Async<Results<Match & {kind:'id',id:string}>>
  search(options:Search & {ref:SetOf<string>,count?:false,countMatches?:false,filesWithMatches?:false,filesWithoutMatch?:false}):Async<Results<ReferenceMatch>>
  search(options:Search):Async<Results<Match>>
  cat(path:string,options?:{pack?:string}):Async<string>
}
type GameTarget={mc:string,loader:string,loaderVersion?:string,verified:boolean}
type JavaBase = {pack?:string,mcHome?:string,mapped?:boolean,mappings?:string,namespace?:'srg'|'named'|'obf',limit?:number}
type JavaOptions = JavaBase & {game?:boolean,mixins?:boolean,nested?:boolean,offset?:number,inherited?:boolean,paths?:SetOf<string>}
type JavaOp = 'class'|'members'|'refs'|'callers'|'parents'|'children'|'overrides'|'annotations'|'mixins'|'map'
type MixinEvidence = {mixedBy?:string[],mixinEvidence?:'declared'|'runtime.MixinMerged',mixinsPartial?:boolean}
type SymbolRow = Data & MixinEvidence & {path?:string,symbol?:string,owner?:string,kind?:string,caller?:string}
export const mcjava:Record<JavaOp,(symbol:string,options?:JavaOptions)=>{rows:SymbolRow[],scope:Data & {target?:GameTarget},ok:boolean,complete:boolean,skippedNested:number,nestedRead:number,limited:boolean,nextOffset:number|null,issues:string[]}>
export const mcdecomp:{read(path:string,options?:JavaBase & {class?:string,method?:string,package?:string,bytecode?:boolean,sources?:string}):{files:{name:string,code:string}[],kind:string,gameTarget?:GameTarget}}
export type Tag = {type:1|2|3|5|6,value:number}|{type:4,value:bigint}|{type:8,value:string}|{type:10,value:Map<string,Tag>}|{type:7|9|11|12,value:Tag[],element:number}
type Nbt = {name:string,root:Tag}
type NbtOptions = {pack?:string,from?:'auto'|'nbt'|'snbt'|'mca',to?:'nbt'|'snbt',chunk?:readonly [number,number],compression?:'keep'|'gzip'|'zlib'|'none',path?:string,out?:string,input?:string|Uint8Array,pretty?:boolean}
type TagPreview={type:string,snbt?:string,size?:number,element?:string,truncated?:boolean,preview?:string}
export const mcnbt:{
  diff(before:Tag,after:Tag,options?:{path?:string,limit?:number}):{changed:boolean,truncated:boolean,
    rows:{path:string,before:TagPreview|null,after:TagPreview|null}[]}
  read(path:string,options?:NbtOptions):{path:string,pointer:string,type:string,out?:string,snbt?:string,warnings?:string[]}
  parse(source:string):Nbt
  stringify(tag:Tag,pretty?:boolean):{snbt:string,warnings:string[]}
  encode(root:Tag,name?:string):Uint8Array
  decode(bytes:Uint8Array):Nbt
  at(root:Tag,pointer?:string):Tag
  types:readonly string[]
}

type Range={offset?:number,limit?:number}
type Filter=Range & {id?:string,text?:string}
export type Page<T=Data>={source:string,rows:T[],scanned?:number,partial?:boolean,hostReload?:number,view?:string,nextCursor?:string|null,offsetMode?:string,skipped?:number,unresolved?:Record<string,number>,nextOffset?:number|null,suggestions?:string[],
  conflicts?:{entry:string,tag:string,listed:boolean,bound:boolean}[]}
type CatalogEntry=Data & MixinEvidence & Id & {implementation?:string}
type Browse<T=CatalogEntry,O=Filter>=(options?:O)=>Async<Page<T>>
type Resource={source:string,id:string,found:boolean,selected:string|null,stack:string[],content?:string,
  partial?:boolean,skipped?:'too_large'|'binary'|'not_utf8'|'read_failed',maxBytes?:number,bytes?:number,sha256?:string}
type Item=Data & {id?:string,label?:string,count?:number,descriptionKey?:string,displayKey?:string,tags?:string[],snbt?:string|null,empty?:boolean,variant:string}
type StackData={hasNbt?:boolean,snbt?:string,nbtOmitted?:boolean}
type Ingredient=StackData & {id:string|null,count:number,conditional?:boolean}
type RecipeTerms={chance?:number|null,maxChance?:number,tierChanceBoost?:number,perTick?:boolean}
type SlotTerms={reader?:string,attributes?:RecipeTerms & Data}
type ItemResult=RecipeTerms & {slot?:number,alternatives?:number} & (Ingredient|
  (StackData & Id & {minCount:number,maxCount:number,count?:never}))
type FluidResult=RecipeTerms & StackData & Id & {amount:number,slot?:number}
type Recipe=CatalogEntry & {type?:string,serializer?:string,duration?:number,width?:number,height?:number,result?:Ingredient,preview?:Ingredient,
  typeError?:string,serializerError?:string,
  conditional?:boolean,relation?:'single'|'base'|'independent',
  inputSource?:string,inputError?:string,
  matchedInput?:((Ingredient|FluidResult) & SlotTerms & {slot:number,source:string,role?:'base'|'template'|'addition'}),
  fluidInputs?:(FluidResult & {slot:number,source:string})[],fluidInputsPartial?:boolean,reason?:string,partial?:boolean,special?:boolean,
  matchedOutput?:ItemResult|FluidResult,outputsOmitted?:number,fluidsOmitted?:number,
  ingredients?:(SlotTerms & {empty?:boolean,choices:Ingredient[],total:number|null,role?:string,opaque?:boolean,error?:string})[],outputs?:ItemResult[],
  fluids?:FluidResult[],outputSources?:string[],
  outputCoverage?:{items:'single'|'base'|'primary'|'reader'|'none',fluids:'empty'|'reader'|'none'},primaryError?:string,
  extensions?:Record<string,Data>,detailError?:string}
type ViewerItem=string|{fluid:string}
type ViewerRequest=Range & {input?:ViewerItem,output?:ViewerItem,category?:string}
type Stage='server'|'client'|'startup'
type ScriptOptions=Filter & {stage?:Stage}
type ZenOptions=Filter & {stage?:string}
type ScriptEntry=Data & Id & {membersOf?:string}
type Signature=ScriptEntry & {kind:string,parameters?:{name:string|null,type:string,varargs:boolean}[],returns?:string,java?:string,owner?:string}
type Schema=ScriptEntry & {call:string,mode?:'json'|'schema',overloads?:{arity:number,parameters:string[],kind?:'json'}[],fields?:Array<Data & {name:string,role:string,optional:boolean}>}
type ScriptSpec={topics:string[],stages?:string[],defaultStage:string,clientStages?:string[],suffix?:string,root?:string}
export type PluginTarget={
  minecraft:string, loader:string, loaderVersion?:SetOf<string>, mods:Record<string,SetOf<string>>
}
export type PluginManifest={api:1,id:string,side:'client'|'server'|'both',targets:readonly PluginTarget[]}
export type PluginSelection={ [field:string]:string|{
  from?:string, type?:string, static?:string, call?:string, constant?:string, optional?:boolean
} & ({select:PluginSelection,each?:never,format?:never}|{each:PluginSelection,select?:never,format?:never}|
  {format?:'string'|'class'|'ingredient'|'stack',select?:never,each?:never}) }
type PluginEnvironment={
  readonly minecraft:string, readonly loader:string, readonly loaderVersion?:string|null,
  readonly client:boolean, readonly mods:Readonly<Record<string,string|null>>
}
type Registration<T> = <S extends PluginSelection>(
  id:string, options:{select:S,type?:string,whenMissing?:string} & T,
  transform?:(snapshot:Record<keyof S,unknown>,params:Data)=>Data|null|Promise<Data|null>
)=>void
export interface PluginAPI extends PluginEnvironment {
  block:Registration<{sided?:boolean}>
  hud:Registration<{}>
  screen:Registration<{}>
  recipe:Registration<{type:string,recipeId?:string}>
  query:Registration<{description:string}>
  play:Registration<{description:string}>
}
type Instruction={op:string,owner?:string,name?:string,desc?:string,index?:number,type?:string,value?:string}
type StartupChange={method:string,at:number} & (
  {constant:string|number,after?:never}|{after:readonly Instruction[],constant?:never})
export interface StartupPluginAPI extends PluginEnvironment {
  transform(className:string,options:{methods:readonly string[]},callback:(
    snapshot:{name:string,methods:{name:string,desc:string,instructions?:Instruction[]}[]}
  )=>StartupChange|null|Promise<StartupChange|null>):void
}
type PluginError={file:string,message:string,line?:number}
export type ProjectPlugins={directory?:string,runtime:'node',api:1,enabled:Data[],skipped:Data[],startupError?:PluginError,
  operations:{id:string,kind:'play'|'query',description:string}[],startupEnabled:boolean,startupSkipped?:Data[],active:Record<string,string[]>,error?:PluginError,
  readerErrors?:Record<string,PluginError>,restartRequired?:boolean,
  startup?:{file:string,target?:string,status:'pending'|'applied'|'skipped'|'error',error?:string}[]}
type Session=Data & {mode:string,operations:string[],protocol:number,minecraft?:string,loader?:string,loaderVersion?:string,hostVersion?:string,recipeViewers?:string[],plugins?:ProjectPlugins,
  recipeReaders?:string[],screenReaders?:string[],scripts?:Record<string,ScriptSpec>,directory?:string,pid?:number,hostReload?:number}
interface Catalog {
  mods:Browse<Id & {name:string,version:string,file:string}>
  packs:Browse
  resource(args:Id & {content?:boolean}):Async<Resource>
}
export interface Query {
  session():Async<Session>
  plugin(id:string,params?:Data):Async<{status:string,data?:Data}>
  script(engine:string,topic:string,options?:Filter & {stage?:string,of?:string}):Async<Page>
  viewer(name:string,options:ViewerRequest & {includeHidden?:boolean}):Async<Page>
  server:Catalog & {
    registry:Browse
    entry:Browse<CatalogEntry,Filter & {registry?:string,tag?:string,mixins?:boolean}>
    item:Browse<CatalogEntry,Filter & {tag?:string,mixins?:boolean}>
    block:Browse<CatalogEntry,Filter & {tag?:string,mixins?:boolean}>
    fluid:Browse<CatalogEntry,Filter & {tag?:string,mixins?:boolean}>
    tag:Browse<Id,Filter & {registry?:string,entry?:string}>
    recipe:Browse<Recipe,Filter & {cursor?:string,details?:boolean,mixins?:boolean,type?:string,serializer?:string,input?:string,output?:string,unresolved?:string}>
    functions:Browse<Id>
    command(options?:{text?:string}):Async<{children:string[],usage:string[],partial:boolean}>
  }
  client:Catalog & {
    item(args:Id & {nbt?:boolean}):Async<Item>
    bindings:Browse<Id & {label:string|null,category:string,key:string,context:string,sharedKey:Id[]}>
  }
  jei:{recipe(args:ViewerRequest & {includeHidden?:boolean}):Async<Page>}
  emi:{recipe(args:ViewerRequest):Async<Page>}
  kubejs:{
    events:Browse<ScriptEntry & {callback?:string,extra?:string,form?:string},ScriptOptions>
    globals:Browse<ScriptEntry,ScriptOptions>
    scripts:Browse<ScriptEntry,ScriptOptions>
    members(args:ScriptOptions & {of:string}):Async<Page<Signature>>
    recipe:Browse<Schema>
  }
  crt:{
    loaders:Browse<Id>
    brackets:Browse<Id & {prefix:string},ZenOptions>
    classes:Browse<ScriptEntry,ZenOptions>
    globals:Browse<ScriptEntry,ZenOptions>
    members(args:ZenOptions & {of:string}):Async<Page<Signature>>
  }
}

export type EventMark={stream:string,cursor:number}
type EventSide='server'|'client'|'host'
export type EventRow={seq:number,at:number,kind:string,side:EventSide,source:string,data:Data}
export type EventBatch=EventMark & {dropped:number,more:boolean,rows:EventRow[]}
type Events={after?:number|EventMark,stream?:string,limit?:number,wait?:number,side?:EventSide,kind?:string,where?:Data}
export interface Watch {
  mark():Async<EventMark>
  read(options?:Events):Async<EventBatch>
  follow(options?:Events & {signal?:{readonly aborted:boolean}}):AsyncGenerator<EventBatch>
}
type SpeedOptions={rate:number,seconds?:number,lease?:string} & (
  {center:XYZ,radius:number,dimension?:string}|{center?:never,radius?:never,dimension?:never})
type SpeedStats={rate:number,worldRate:number,worldTicks:number,elapsedMs:number,worldTps:number,
  region?:{scope:'block_entities',center:XYZ,radius:number,dimension:string,tickers:number,extraRounds:number,extraCalls:number,
    failure?:{pos:XYZ,type:string,message:string|null}}}
type Clock={rate:number,worldSpeedAvailable:boolean,speed?:SpeedStats,lastSpeed?:SpeedStats & {reason:string},scope:'server.levels',paused:boolean,simulated:number,remaining:number,leaseMs:number,available:boolean}
type Step=Clock & {from:number,advanced:number}
type Hold=Clock & {lease:string,wasPaused:boolean}
type Held={lease:string,step(ticks?:number):Async<Step>,renew():Async<Hold>}
export interface Control {
  status():Async<Clock>
  command(options:{text:string,as?:'console'|'player'}):Async<{sent:boolean,value:number,messages:string[],partial:boolean,request:string}>
  reload(options:{scope:'resources'|'data'}):Async<{request:string,completed:boolean,verified:boolean,hostReload:number}>
  reload(options:{scope:'plugins'}):Async<{request:string,side:'host',scope:'plugins',completed:boolean,verified:false,hostReload:number,plugins:ProjectPlugins}>
  speed(options:SpeedOptions):Async<Hold>
  withSpeed<T>(options:SpeedOptions & {lease?:never},run:(control:Pick<Held,'lease'|'renew'>)=>T|Promise<T>):Async<T>
  pause(options?:{lease?:string,seconds?:number}):Async<Hold>
  step(options:{lease:string,ticks?:number}):Async<Step>
  resume(options:{lease:string}):Async<Clock>
  withPaused<T>(run:(control:Held)=>T|Promise<T>,options?:{seconds?:number}):Async<T>
}
export type Candidate=({path:string,content:string|Uint8Array}|{paths:string[],path?:string}|{files:Record<string,string|Uint8Array>}) & {
  stage?:string,type?:string,pack?:string,details?:boolean
}
type Lookup={source:string,topic:string,args?:Data,id?:string}
export type Diagnostic=Data & {
  path:string,line?:number|null,column?:number|null,pointer?:string,stage?:string,severity:'error'|'warning',code:string,message:string
  lookup?:Lookup,suggestions?:{id:string,lookup:Lookup}[],arity?:number,arities?:number[],variadicFrom?:number
}
type CheckStatus='passed'|'failed'|'partial'|'unsupported'
export type CheckResult={
  ok:boolean,status:CheckStatus,skipped:number,errors:number,warnings:number
  files:{path:string,diskPath?:string,resourceId?:string,type:string,stage?:string,status:CheckStatus,checks:Data[],skipped:Data[],diagnostics:Diagnostic[],truncated?:boolean}[]
}
export type Dev={check(candidate:Candidate):Async<CheckResult>}
export const mcdev:Dev


type XYZ=readonly [number,number,number]
type XY=readonly [number,number]
type Hand='main'|'off'
type Button='left'|'right'
type Ref={ref:string}
type Pinned=Ref|{pos:XYZ}
type Dimension={dimension?:string}
type Face='up'|'down'|'north'|'south'|'east'|'west'
type Point={face:Face,local:XYZ,tolerance:number,item?:string|null,region?:string,sneaking?:boolean,state?:Record<string,string>}
type Entity=Data & Id & {uuid:string,pos:XYZ,name:string,yaw:number,pitch:number,dimension:string,alive:boolean,health?:number}
type Player=Entity & {selected:number,hotbar:{index:number,item:string|null,count:number}[],mainHand:Ingredient,offHand:Ingredient}
type Block=Ref & Id & {pos:XYZ,hasBlockEntity:boolean,liveType:string|null}
type Screen=Ref & {frame:string,type:string,title:string,menu:string|null,width:number,height:number,
  extensions:Data,widgetSource:'extended'|'none'|'vanilla',page:{total:number,matched:number,offset:number,more:boolean},
  widgets:(Data & Ref & {kind:string,label:string,x:number,y:number,width:number,height:number,enabled:boolean,source?:string,data?:Data})[]}
type Menu=Data & Ref & {revision:number,synced:boolean,cursor:{item:string,count:number}|null,
  slots:(Data & Ref & {index:number,area:string,item:string|null,count:number,active:boolean,backingIndex:number,
    menuX:number,menuY:number,guiX?:number,guiY?:number})[],
  confirmation?:{source:'server.packet'|'server.prediction_match',slot:number,mode:string,changedSlots:number[],cursorChanged:boolean}}
type Capture=Data & {frame:string,skipped?:'same_frame',unchanged?:boolean,imageId?:string,path?:string,
  width?:number,height?:number,guiWidth?:number,guiHeight?:number,bytes?:number,png?:string}
type Location=Filter & Dimension & {uuid?:string,center?:XYZ,radius?:number}
type Select=Record<string,{from:string,face?:Face|'unsided',keys?:string[],slots?:number[]}>
type Mouse={frame:string,x:number,y:number}
type TargetKey={key:string}|{button:Button|'middle'|'back'|'forward'|'aux6'|'aux7'|'aux8'}|{binding:string}
export type InputAction=({type:'down'|'up'|'tap'|'repeat'} & TargetKey)|{type:'wait',ticks:number}|{type:'move',x:number,y:number}|
  {type:'moveBy'|'scroll',dx?:number,dy:number}|{type:'text',text:string}
type Receipt={completed:boolean,reason:string,ticks:number,sent:boolean,actions:number}
export interface Play {
  plugin(args:{id:string,params?:Data}):Async<{status:string,data?:Data}>
  device(options?:{id?:string}):Async<{enabled:boolean,bindings?:Data[],device?:Data,screen:Screen|null,window:XY,pixels:XY,gui:XY}>
  input(args:{sequence:InputAction[],frame?:string,confirm?:boolean}):Async<Receipt>
  bind(args:{id:string,ticks?:number,frame?:string,confirm?:boolean}):Async<Receipt>
  move(args:{direction:'forward'|'back'|'left'|'right',ticks:number,sprint?:boolean,sneak?:boolean,jump?:boolean,confirm?:boolean}):Async<Receipt>
  walk(args:{to:XYZ,maxTicks?:number,tolerance?:number,confirm?:boolean}):Async<Receipt & {server:Entity}>
  observe():Async<{source:string,screen:Screen|null,player:Player,focus:Data,target:(Id & {pos:XYZ,face:Face,ref?:string})|null,entity:{uuid:string,type:string}|null}>
  player():Async<Player>
  stack(options?:{hand?:Hand,nbt?:boolean}|{slot:number,nbt?:boolean}):Async<Item>
  select(args:{index:number}):Async<Player>
  inventory():Async<Screen>
  aim(args:Pinned & {point?:Point}):Async
  turn(args:{yaw?:number,pitch?:number}):Async
  use(args?:{hand?:Hand,ref?:string,point?:Point}):Async
  attack(args?:{ref?:string,uuid?:string}):Async
  respawn():Async
  screen(options?:{text?:string,kind?:string,limit?:number,offset?:number}):Async<Screen|null>
  menu():Async<Menu>
  hud(args?:{ref?:string,point?:Point}):Async
  capture(args:{frame:string,out?:string,since?:string|null,sinceFrame?:string}):Async<Capture>
  capture(args?:{ref?:string,point?:Point,out?:string,since?:string|null}):Async<Data & {image:Capture}>
  click(args:Ref|(Mouse & {button?:Button})):Async<Screen|null>
  scroll(args:Mouse & {amount:number}):Async<Screen|null>
  drag(args:{frame:string,path:XY[],button?:Button}):Async<Screen|null>
  type(args:Ref & {text:string}):Async<Screen|null>
  key(args:Ref & {key:'escape'|'enter'|'tab'|'backspace'|'right'|'left'|'down'|'up'}):Async<Screen|null>
  close(args:Ref):Async<Screen|null>
  slot(args:Ref & {mode?:'left'|'right'|'shift'}):Async<Menu>
  at(args:Pinned & Dimension):Async<Block & {state:Data}>
  blocks(args:Range & Dimension & {center:XYZ,radius:number|XYZ,where?:{id?:string,hasBlockEntity?:boolean}}):Async<Page<Block> & {matches:number,coverage:Data}>
  providers():Async<{providers:Data[]}>
  inspect(args:(Pinned|{refs:string[]}) & Dimension & {select:Select}):Async
  simulate(args:Pinned & Dimension & {request:Data}):Async
  surface(args:Pinned & {face:Face,uv:XY[]}):Async
  entities:Browse<Entity,Location>
  players:Browse<Entity,Location>
}
export interface Host {
  directory:string
  query:Query
  play:Play
  watch:Watch
  ctl:Control
  dev:Dev
  close():void
}
export const mcbench:{connect(options?:{session?:string,timeoutMs?:number}):Async<Host>}
