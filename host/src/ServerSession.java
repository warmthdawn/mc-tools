package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import static dev.mcbench.Wire.*;

final class ServerSession implements Wire.Session {
    static final List<String> OPS=List.of("session.describe","runtime.find","recipes.find",
        "block.read","block.inspect","block.simulate","world.providers","world.blocks","world.inspect");
    private final MinecraftServer server;
    private final Map<ServerLevel,ServerViews> dimensions=new IdentityHashMap<>();
    ServerSession(MinecraftServer server){this.server=server;}

    static List<String> operations(){
        var all=new ArrayList<>(OPS);
        all.addAll(GameQueries.SERVER);
        all.addAll(Events.OPS);
        all.addAll(Scene.OPS);
        return all;
    }
    private JsonElement dispatch(String op,JsonObject args){
        if(!server.m_130010_())throw fail("server_stopping");
        if(op.equals("session.describe"))return obj("source","game","mode","dedicated",
            "minecraft","1.20.1","protocol",VERSION,"operations",operations(),"tick",server.m_129921_());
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
        if(!operations().contains(op) || (op.equals("recipes.find") && args.has("viewer")))throw fail("unsupported");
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
