package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import static dev.mcbench.Wire.*;

final class ServerSession implements Wire.Session {
    static final List<String> OPS=List.of("session.describe","runtime.find",
        "block.read","block.inspect","block.simulate","world.providers","world.blocks","world.inspect");
    private final MinecraftServer server;
    private long generation;
    private final Map<ServerLevel,ServerViews> dimensions=new IdentityHashMap<>();
    ServerSession(MinecraftServer server){this.server=server;}

    static List<String> operations(){
        var all=new ArrayList<>(OPS);
        all.addAll(GameQueries.SERVER);
        all.addAll(Events.OPS);
        all.addAll(Controls.OPS);
        all.addAll(Scripts.operations());
        for(var key:Candidates.SERVER)if(!all.contains(key))all.add(key);
        all.addAll(Scene.OPS);
        ProjectPlugins.operations(all,false);
        return all;
    }
    private JsonElement dispatch(String op,JsonObject args){
        if(generation!=Controls.changes.get()){dimensions.clear();generation=Controls.changes.get();}
        if(!server.m_130010_())throw fail("server_stopping");
        if(op.equals("session.describe"))return Workbench.capabilities(obj("source","game","mode","dedicated",
            "minecraft",Platform.MINECRAFT,"protocol",VERSION,"operations",operations(),"tick",server.m_129921_()));
        if(op.equals("plugin.query"))return ProjectPlugins.call("query",server,args);
        if(Candidates.SERVER.contains(op))return Candidates.check(server,op,args);
        if(Scripts.matches(op)){
            if(Scripts.client(op,args))throw fail("client_required");
            return Scripts.dispatch(op,args);
        }
        ServerLevel level=server.m_129783_();
        if(args.has("dimension")){
            String id=str(args,"dimension");
            args.remove("dimension");
            level=null;
            for(var candidate:server.m_129785_()){
                if(candidate.m_46472_().m_135782_().toString().equals(id)){level=candidate;break;}
            }
            if(level==null)throw fail("unknown_dimension");
        }
        if(Scene.OPS.contains(op))return Scene.read(level,args,op);
        if(GameQueries.SERVER.contains(op))return GameQueries.server(server,level,op,args);
        var views=dimensions.computeIfAbsent(level,ServerViews::new);
        return views.call(op,args);
    }

    @Override public JsonElement call(String op,JsonObject args){
        if(!operations().contains(op) && !Scripts.matches(op))throw fail("unsupported");
        if(Controls.OPS.contains(op)){
            var started=CompletableFuture.supplyAsync(()->Controls.start(server,null,op,args),server);
            return Controls.await(started.thenCompose(f->f));
        }
        var future=new CompletableFuture<JsonElement>();
        server.execute(()->{
            if(future.isDone())return;
            try{future.complete(dispatch(op,args));}
            catch(Throwable ex){future.completeExceptionally(ex);}
        });
        try{return future.get(8,TimeUnit.SECONDS);}
        catch(ExecutionException ex){
            if(ex.getCause() instanceof RuntimeException err)throw err;
            throw fail("server_error");
        }catch(InterruptedException|TimeoutException ex){
            future.cancel(false);
            throw fail("thread_timeout");
        }
    }
}
