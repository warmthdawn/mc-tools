package dev.mcbench;

import com.google.gson.*;
import java.io.*;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.*;
import javax.script.*;
import net.minecraft.world.item.crafting.Ingredient;
import static dev.mcbench.Wire.*;

// Only the explicitly selected local directory is executable. The socket has
// no operation for supplying source, a path, a class name or a callback.
public final class ProjectPlugins {
    private static final String RELOAD="control.plugins";
    private static final ClassLoader GAME=ProjectPlugins.class.getClassLoader();
    static final class Registry {
        final Map<String,BiConsumer<Object,Object>> screens=new TreeMap<>();
        final Map<String,Supplier<JsonObject>> hud=new TreeMap<>();
        final Map<String,BlockReaders.Entry> blocks=new TreeMap<>();
        final Map<String,GameQueries.Reader> recipes=new TreeMap<>();
        final Map<String,List<String>> files=new TreeMap<>();
        final Map<String,JsonObject> faults=new ConcurrentSkipListMap<>();
    }
    static volatile Registry active=new Registry();
    private final ReentrantReadWriteLock lock=new ReentrantReadWriteLock(true);
    private final boolean client;
    private Object project;
    private JsonObject error;
    private String prelude;

    private ProjectPlugins(boolean client){this.client=client;}
    static Wire.Session attach(Wire.Session host,boolean client){
        if(System.getProperty("mcbench.plugins","").isBlank())return (op,args)->{
            if(op.equals(RELOAD))throw fail("plugins_disabled");
            return host.call(op,args);
        };
        var plugins=new ProjectPlugins(client);
        plugins.load();
        return (op,args)->{
            if(op.equals(RELOAD)){
                if(args.size()!=0)throw fail("unexpected_arguments");
                return plugins.reload();
            }
            // No in-flight query may mix two reader generations. Session caches
            // and cursors see the same generation bump as a data reload.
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
    private JsonObject status(){
        var row=new JsonObject();
        if(project!=null)try{
            row=JSON.toJsonTree(project.getClass().getMethod("status").invoke(project)).getAsJsonObject();
        }catch(ReflectiveOperationException ex){row.add("bridgeError",problem("agent",ex));}
        row.add("active",JSON.toJsonTree(active.files));
        if(error!=null)row.add("error",error);
        if(!active.faults.isEmpty())row.add("readerErrors",JSON.toJsonTree(active.faults));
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
        while(e instanceof InvocationTargetException wrap&&wrap.getCause()!=null)e=wrap.getCause();
        String message=e.toString();
        var row=obj("file",file,"message",message.substring(0,Math.min(1024,message.length())));
        if(e instanceof ScriptException js&&js.getLineNumber()>0)row.addProperty("line",js.getLineNumber());
        else for(var frame:e.getStackTrace())if(file.equals(frame.getFileName())&&frame.getLineNumber()>0){
            row.addProperty("line",frame.getLineNumber());break;
        }
        return row;
    }
    @SuppressWarnings("unchecked")
    private void load(){
        String file="agent";
        try{
            if(project==null){
                var entry=Class.forName("dev.mcbenchjs.Agent",true,ClassLoader.getSystemClassLoader());
                project=Objects.requireNonNull(entry.getMethod("project").invoke(null),"Missing project agent");
            }
            if(prelude==null)try(var in=ProjectPlugins.class.getResourceAsStream("/mcbench-plugin.js")){
                prelude=new String(in.readAllBytes(),StandardCharsets.UTF_8);
            }
            var type=project.getClass();
            var scripts=(Map<String,String>)type.getMethod("scripts").invoke(project);
            var create=type.getMethod("engine",ClassLoader.class);
            var next=new Registry();
            for(var source:scripts.entrySet()){
                file=source.getKey();
                var js=(ScriptEngine)create.invoke(project,GAME);
                var register=new Registration(next,file,client);
                js.put("__mcbench",register);
                js.put(ScriptEngine.FILENAME,"mcbench-plugin.js");
                js.eval(prelude);
                js.put(ScriptEngine.FILENAME,file);
                try{js.eval(source.getValue());}finally{register.open=false;}
            }
            if(!next.recipes.isEmpty())GameQueries.includeBuiltins(next.recipes);
            active=next;
            error=null;
        }catch(Exception|LinkageError|StackOverflowError e){
            error=problem(file,e);
            System.err.println("[mcbench] project plugins "+error);
        }
    }

    public static final class Registration {
        private final Registry next;
        private final String file;
        private final boolean client;
        private boolean open=true;
        Registration(Registry next,String file,boolean client){
            this.next=next;this.file=file;this.client=client;
            next.files.put(file,new ArrayList<>());
        }
        public boolean isClient(){return client;}
        public JsonObject json(String value){
            if(value==null||value.length()>131072)throw new IllegalArgumentException("Expected an object up to 128 KiB");
            return JsonParser.parseString(value).getAsJsonObject();
        }
        private <T> void add(Map<String,T> map,String kind,String id,boolean reserved,int max,T value){
            if(!open)throw new IllegalStateException("Registration is closed");
            if(!HudReaders.valid(1,id)||id.startsWith("be:")||reserved||map.containsKey(id))
                throw new IllegalArgumentException("Invalid or duplicate "+kind+" reader "+id);
            if(map.size()>=max)throw new IllegalArgumentException("Too many "+kind+" readers");
            map.put(id,value);
            next.files.get(file).add(kind+" "+id);
        }
        private synchronized <T> T read(String id,Supplier<T> callback){
            try{return callback.get();}
            catch(RuntimeException|LinkageError|StackOverflowError ex){
                next.faults.put(id,problem(file,ex));
                throw new IllegalArgumentException("Project reader failed "+id,ex);
            }
        }
        public void screen(String id,BiConsumer<Object,Object> fn){
            if(!client)return;
            add(next.screens,"screen",id,ScreenReaders.builtin(id),16,(screen,view)->
                read(id,()->{fn.accept(screen,view);return null;}));
        }
        public void hud(String id,Supplier<JsonObject> fn){
            if(!client)return;
            add(next.hud,"hud",id,HudReaders.builtin(id),16,()->read(id,fn));
        }
        public void block(String id,boolean sided,BiFunction<Object,Object,JsonObject> fn){
            add(next.blocks,"block",id,BlockReaders.builtin(id),64,new BlockReaders.Entry(sided,
                (target,face)->read(id,()->fn.apply(target,face))));
        }
        public GameQueries.RecipeSlot slot(Ingredient ingredient,JsonObject attributes){
            if(attributes!=null)BlockReaders.bounded(attributes);
            return new GameQueries.RecipeSlot(ingredient,attributes);
        }
        public void recipe(String id,String className,BiFunction<Object,Object,JsonObject> outcomes,
                           Function<Object,List<GameQueries.RecipeSlot>> inputs) throws ClassNotFoundException {
            Class<?> type=Class.forName(className,false,GAME);
            add(next.recipes,"recipe",id,false,64,new GameQueries.Reader(
                (r,stacks)->type.isInstance(r)?read(id,()->outcomes.apply(r,stacks)):null,
                inputs==null?null:r->type.isInstance(r)?read(id,()->inputs.apply(r)):null));
        }
    }
}
