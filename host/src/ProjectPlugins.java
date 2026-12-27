package dev.mcbench;

import com.google.gson.*;
import dev.mcbenchbridge.NodeWorker;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.*;
import static dev.mcbench.Wire.*;

/** The client protocol exposes only previously registered names. Trusted code
 * lives in the directory selected at process launch, never in a request. */
public final class ProjectPlugins {
    private static final String RELOAD="control.plugins";
    static final class Registry {
        final Map<String,BiConsumer<Object,Object>> screens=new TreeMap<>();
        final Map<String,Supplier<JsonObject>> hud=new TreeMap<>();
        final Map<String,BlockReaders.Entry> blocks=new TreeMap<>();
        final Map<String,GameQueries.Reader> recipes=new TreeMap<>();
        final Map<String,Binding> operations=new TreeMap<>();
        final Map<String,List<String>> files=new TreeMap<>();
        final Map<String,JsonObject> faults=new ConcurrentSkipListMap<>();
        final JsonArray skipped=new JsonArray(),modules=new JsonArray();
        NodeWorker worker;
    }
    static volatile Registry active=new Registry();
    private final ReentrantReadWriteLock lock=new ReentrantReadWriteLock(true);
    private final JsonObject env;
    private final Supplier<Object> client;
    private JsonObject error,startupError;
    private String fingerprint;
    private ProjectPlugins(JsonObject env,Supplier<Object> client){this.env=env;this.client=client;}
    static Wire.Session attach(Wire.Session host,JsonObject env,Supplier<Object> client){
        if(System.getProperty("mcbench.plugins","").isBlank())return (op,args)->{
            if(op.equals(RELOAD))throw fail("plugins_disabled");
            return host.call(op,args);
        };
        var plugins=new ProjectPlugins(env,client);
        plugins.load();
        return (op,args)->{
            if(op.equals(RELOAD)){
                if(args.size()!=0)throw fail("unexpected_arguments");
                return plugins.reload();
            }
            var lock=plugins.lock.readLock();
            lock.lock();
            try{
                var value=host.call(op,args);
                if(op.equals("session.describe")){
                    var row=value.getAsJsonObject();
                    row.getAsJsonArray("operations").add(RELOAD);
                    row.add("plugins",plugins.status());
                }
                return value;
            }finally{lock.unlock();}
        };
    }
    static void operations(List<String> target,boolean client){
        for(String kind:client?List.of("query","play"):List.of("query"))
            if(active.operations.values().stream().anyMatch(b->b.kind.equals(kind)))target.add("plugin."+kind);
    }
    static JsonObject call(String kind,Object root,JsonObject args){
        var binding=active.operations.get(kind+" "+str(args,"id"));
        if(binding==null)throw fail("unknown_plugin_operation");
        if(!Set.of("id","params").containsAll(args.keySet()))throw fail("unexpected_arguments");
        var params=args.has("params")?args.getAsJsonObject("params"):new JsonObject();
        if(params.toString().length()>8192)throw fail("bad_params");
        try{
            var data=binding.read(root,null,null,params);
            return data==null?obj("status","absent"):BlockReaders.bounded(data);
        }catch(RuntimeException|LinkageError ex){throw fail("reader_error");}
    }
    private JsonObject status(){
        var r=active;
        var row=obj("directory",System.getProperty("mcbench.plugins"),"runtime","node","api",1,
            "active",r.files,"enabled",r.modules,"skipped",r.skipped,"startupEnabled",false);
        var ops=new JsonArray();
        for(var b:r.operations.values())ops.add(obj("kind",b.kind,"id",b.id,"description",str(b.spec,"description")));
        row.add("operations",ops);
        if(error!=null)row.add("error",error);
        if(!r.faults.isEmpty())row.add("readerErrors",JSON.toJsonTree(r.faults));
        if(System.getProperty("mcbench.startup")!=null){
            if(startupError!=null)row.add("startupError",startupError);
            try{
                var entry=Class.forName("dev.mcbenchjs.Agent",true,ClassLoader.getSystemClassLoader());
                Object project=entry.getMethod("project").invoke(null);
                var value=(String)project.getClass().getMethod("status").invoke(project);
                var state=JsonParser.parseString(value).getAsJsonObject();
                row.addProperty("startupEnabled",true);
                row.add("startup",state.get("startup"));
                row.add("startupSkipped",state.get("skipped"));
                row.addProperty("restartRequired",startupError!=null||!Objects.equals(fingerprint,str(state,"fingerprint")));
            }catch(Exception|LinkageError e){row.add("bridgeError",problem("startup",e));}
        }
        return row;
    }
    private JsonObject reload(){
        var write=lock.writeLock();
        write.lock();
        try{
            load();
            boolean ok=error==null;
            long epoch=ok?Controls.changes.incrementAndGet():Controls.changes.get();
            var result=obj("request",UUID.randomUUID().toString(),"side","host","scope","plugins","completed",ok,
                "verified",false,"hostReload",epoch,"plugins",status());
            Events.live.add(ok?"reload.complete":"reload.failed","host","host",
                obj("request",result.get("request"),"scope","plugins","hostReload",epoch));
            return result;
        }finally{write.unlock();}
    }
    private static JsonObject problem(String file,Throwable e){
        if(e instanceof NodeWorker.Failure failure){
            var row=failure.detail.deepCopy();
            if(!file.equals("runtime"))row.addProperty("file",file);
            return row;
        }
        String message=e.toString();
        return obj("file",file,"message",message.substring(0,Math.min(1024,message.length())));
    }
    private void load(){
        String file="runtime";
        var next=new Registry();
        try{
            next.worker=new NodeWorker(env,false);
            var data=next.worker.description;
            fingerprint=str(data,"fingerprint");
            startupError=data.getAsJsonObject("startupError");
            next.skipped.addAll(data.getAsJsonArray("skipped"));
            next.modules.addAll(data.getAsJsonArray("enabled"));
            for(var source:data.getAsJsonArray("declarations")){
                var spec=source.getAsJsonObject();
                file=str(spec,"file");
                String kind=str(spec,"kind"),id=str(spec,"id");
                if(spec.has("whenMissing")&&builtin(kind,str(spec,"whenMissing"))){
                    next.skipped.add(obj("file",file,"id",id,"reason","already_provided","by",str(spec,"whenMissing")));
                    continue;
                }
                if(!HudReaders.valid(1,id)||id.startsWith("be:")||id.startsWith("neoforge:")||builtin(kind,id))
                    throw new IllegalArgumentException("Invalid or duplicate "+kind+" "+id);
                new Binding(next,spec).register(client);
            }
            if(!next.recipes.isEmpty())GameQueries.includeBuiltins(next.recipes);
            var previous=active;
            active=next;
            error=null;
            if(previous.worker!=null)previous.worker.close();
        }catch(Exception|LinkageError|StackOverflowError e){
            if(next.worker!=null)next.worker.close();
            error=problem(file,e);
            System.err.println("[mcbench] project plugins "+error);
        }
    }
    static boolean builtin(String kind,String id){
        return switch(kind){
            case "screen" -> ScreenReaders.builtin(id);
            case "hud" -> HudReaders.builtin(id);
            case "block" -> BlockReaders.builtin(id);
            case "recipe" -> GameQueries.builtin(id);
            default -> false;
        };
    }
    private record RecipeData(JsonObject outcomes,List<GameQueries.RecipeSlot> inputs){}
    private static final class Binding {
        final Registry owner;
        final JsonObject spec;
        final String id,file,key,kind;
        final Class<?> type;
        Binding(Registry owner,JsonObject spec){
            this.owner=owner;this.spec=spec;
            id=str(spec,"id");file=str(spec,"file");key=str(spec,"key");kind=str(spec,"kind");
            type=spec.has("type")?PluginSnapshot.type(str(spec,"type")):null;
            PluginSnapshot.validate(spec.getAsJsonObject("select"),0);
        }
        void register(Supplier<Object> client){
            switch(kind){
                case "screen" -> owner.screens.put(id,(screen,view)->{
                    var data=read(screen,null,null,null);
                    if(data!=null)ScreenReaders.apply(view,data);
                });
                case "hud" -> owner.hud.put(id,()->read(client.get(),null,null,null));
                case "block" -> owner.blocks.put(id,new BlockReaders.Entry(GameQueries.flag(spec,"sided"),
                    (block,face)->read(block,face,null,null)));
                case "recipe" -> owner.recipes.put(id,new GameQueries.Reader(
                    (r,stacks)->recipe(r,stacks).outcomes(),(r,stacks)->recipe(r,stacks).inputs()));
                case "query","play" -> owner.operations.put(key,this);
                default -> throw new IllegalArgumentException(kind);
            }
            if(owner.screens.size()>16||owner.hud.size()>16||owner.blocks.size()>64||owner.recipes.size()>64)
                throw new IllegalArgumentException("Too many readers");
            owner.files.computeIfAbsent(file,k->new ArrayList<>()).add(key);
        }
        RecipeData recipe(Object value,GameQueries.RecipeStacks stacks){
            if(type!=null&&!type.isInstance(value)||spec.has("recipeId")&&!str(spec,"recipeId").equals(stacks.recipeId))
                return EMPTY;
            return (RecipeData)stacks.pluginResults.computeIfAbsent(this,ignored->{
                var snapshot=new PluginSnapshot(null,stacks);
                var row=read(value,null,snapshot,null);
                if(row==null)return EMPTY;
                try{
                    var inputs=snapshot.inputs(row);
                    return new RecipeData(row.size()==0?null:row,inputs);
                }catch(RuntimeException ex){owner.faults.put(key,problem(file,ex));throw ex;}
            });
        }
        static final RecipeData EMPTY=new RecipeData(null,null);
        JsonObject read(Object root,Object face,PluginSnapshot snapshot,JsonObject args){
            if(type!=null&&!type.isInstance(root))return null;
            try{
                if(snapshot==null)snapshot=new PluginSnapshot(face,null);
                JsonObject data=snapshot.select(root,spec.getAsJsonObject("select"));
                if(!GameQueries.flag(spec,"callback"))return data;
                var result=owner.worker.call(key,data,args,false);
                return result.isJsonNull()?null:result.getAsJsonObject();
            }catch(RuntimeException|LinkageError|StackOverflowError e){
                owner.faults.put(key,problem(file,e));
                throw new IllegalArgumentException("Project reader failed "+key,e);
            }
        }
    }
}
