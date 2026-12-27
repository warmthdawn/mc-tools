package dev.mcbench;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.*;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraft.client.Minecraft;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import static dev.mcbench.Wire.*;

@Mod("mcbench")
public final class Workbench {
    private static final String DIRECTORY=System.getProperty("mcbench.dir","");
    private static final AtomicBoolean started=new AtomicBoolean();
    static JsonObject capabilities(JsonObject row){
        row.addProperty("loader","forge");
        row.add("scripts",Scripts.describe());
        row.add("recipeReaders",JSON.toJsonTree(GameQueries.recipeSources()));
        row.addProperty("directory",net.minecraftforge.fml.loading.FMLPaths.GAMEDIR.get().toAbsolutePath().normalize().toString());
        row.addProperty("hostReload",Controls.changes.get());
        row.addProperty("pid",ProcessHandle.current().pid());
        return row;
    }
    static boolean enabled(){ return !DIRECTORY.isBlank(); }

    private static void start(Wire.Session host,boolean client){
        if(!enabled() || !started.compareAndSet(false,true))return;
        var thread=new Thread(()->{
            try{
                var mods=new JsonObject();
                for(var mod:net.minecraftforge.fml.ModList.get().getMods())
                    mods.addProperty(mod.getModId(),mod.getVersion().toString());
                var env=obj("loader","forge","loaderVersion",mods.get("forge"),"minecraft","1.20.1",
                    "side",client?"client":"server","mods",mods);
                var session=ProjectPlugins.attach(host,env,client?Client::instance:()->null);
                Wire.listen(Path.of(DIRECTORY),()->session);
            }
            catch(Exception ex){System.err.println("[mcbench] Host disabled: "+ex);}
        },"mcbench-local");
        thread.setDaemon(true);
        thread.start();
    }

    @Mod.EventBusSubscriber(modid="mcbench",value=Dist.DEDICATED_SERVER)
    public static final class Dedicated {
        @SubscribeEvent public static void ready(ServerStartedEvent event) {
            if(enabled())start(new ServerSession(event.getServer()),false);
        }
    }

    @Mod.EventBusSubscriber(modid="mcbench",value=Dist.CLIENT)
    public static final class Client implements Wire.Session {
        private final Minecraft mc;
        private volatile GameSession current;
        private static Client host;
        private Object screen;
        Client(Minecraft mc){this.mc=mc;}
        static Object instance(){return host.mc;}

        @SubscribeEvent public static void tick(TickEvent.ClientTickEvent event){
            if(!enabled() || event.phase!=TickEvent.Phase.END)return;
            if(host==null){host=new Client(Minecraft.m_91087_());start(host,true);}
            VirtualInput.tick(host.mc);
            if(host.mc.f_91073_==null)host.current=null;
            var server=host.mc.m_91092_();
            var current=host.mc.f_91080_;
            if(current!=host.screen && server!=null && !server.m_6992_()){
                Events.live.add("screen.change","client","tick.sample",obj(
                    "before",host.screen==null?null:host.screen.getClass().getName(),
                    "after",current==null?null:current.getClass().getName()));
            }
            host.screen=current;
        }

        @Override public JsonElement call(String op, JsonObject args){
            boolean clientScript=Scripts.local(op,args);
            if(ClientQueries.OPS.contains(op)||clientScript){
                // Client configuration is available as soon as the game is loaded.
                var result=CompletableFuture.supplyAsync(()->clientScript?Scripts.dispatch(op,args):ClientQueries.call(mc,op,args),mc);
                try{return result.get(8,TimeUnit.SECONDS);}
                catch(ExecutionException e){
                    if(e.getCause() instanceof Fault f)throw f;
                    throw fail("client_error");
                }catch(InterruptedException|TimeoutException e){result.cancel(false);throw fail("thread_timeout");}
            }
            return dispatch(op,args);
        }
        private synchronized JsonElement dispatch(String op,JsonObject args){
            // One world owns references, independent of how many short-lived CLI processes attach.
            var session=current;
            if(session==null || session.expired()) {
                current=null;
                try{current=session=new GameSession(mc);}
                catch(Fault f){
                    if(!op.equals("session.describe") || !f.getMessage().equals("no_local_world"))throw f;
                    var operations=new java.util.ArrayList<>(ClientQueries.OPS);
                    operations.add("session.describe");
                    operations.addAll(Events.OPS);
                    operations.addAll(Scripts.operations(true));
                    return capabilities(obj("mode","client","protocol",VERSION,"minecraft","1.20.1","operations",operations));
                }
            }
            return session.call(op,args);
        }
    }
}
