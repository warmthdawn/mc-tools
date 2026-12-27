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
        row.addProperty("loader",Platform.LOADER);
        var mods=net.minecraftforge.fml.ModList.get();
        mods.getModContainerById(Platform.LOADER).ifPresent(mod->
            row.addProperty("loaderVersion",mod.getModInfo().getVersion().toString()));
        mods.getModContainerById("mcbench").ifPresent(mod->
            row.addProperty("hostVersion",mod.getModInfo().getVersion().toString()));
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
                var env=obj("loader",Platform.LOADER,"loaderVersion",mods.get(Platform.LOADER),"minecraft",Platform.MINECRAFT,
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

    public static final class Client implements Wire.Session {
        private final Minecraft mc;
        private volatile GameSession current;
        private static Client host;
        private Object screen;
        private ClientUI startUI;
        Client(Minecraft mc){this.mc=mc;}
        static Object instance(){return host.mc;}

        static void tick(){
            if(!enabled())return;
            if(host==null){host=new Client(Minecraft.m_91087_());start(host,true);}
            VirtualInput.tick(host.mc);
            if(host.mc.f_91073_==null)host.current=null;
            if(host.startUI!=null && !host.startUI.beforeWorld())host.startUI=null;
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
                    if(!f.getMessage().equals("no_local_world")
                        || !op.equals("session.describe")&&!ClientUI.SCREENS.contains(op))throw f;
                    var task=CompletableFuture.supplyAsync(()->{
                        if(startUI==null)startUI=new ClientUI(mc);
                        if(!op.equals("session.describe"))return startUI.startScreen(op,args);
                        var operations=new java.util.ArrayList<>(ClientQueries.OPS);
                        operations.add("session.describe");
                        if(startUI.beforeWorld())operations.addAll(ClientUI.SCREENS);
                        operations.addAll(Events.OPS);
                        operations.addAll(Scripts.operations(true));
                        return capabilities(obj("mode","client","virtual",VirtualInput.enabled(),
                            "protocol",VERSION,"minecraft",Platform.MINECRAFT,"operations",operations));
                    },mc);
                    try{return task.get(15,TimeUnit.SECONDS);}
                    catch(ExecutionException e){
                        if(e.getCause() instanceof Fault issue)throw issue;
                        throw fail("client_error");
                    }catch(InterruptedException|TimeoutException e){
                        task.cancel(false);
                        if(!op.equals("session.describe")&&!op.equals("screen.read")&&!op.equals("screen.capture"))throw uncertain();
                        throw fail("thread_timeout");
                    }
                }
            }
            return session.call(op,args);
        }
    }
}
