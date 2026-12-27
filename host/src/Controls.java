package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.commands.CommandSource;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.*;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import static dev.mcbench.Wire.*;

@Mod.EventBusSubscriber(modid="mcbench")
public final class Controls {
    static final List<String> OPS=List.of("control.status","control.pause","control.step","control.resume",
        "control.speed","control.command","control.data");
    static final AtomicLong changes=new AtomicLong();
    @SubscribeEvent public static void tick(TickEvent.ServerTickEvent e){
        if(!Workbench.enabled())return;
        var server=e.getServer();
        if(!server.m_6982_()&&server.m_6992_()){LevelClock.live.reset();return;}
        if(e.phase==TickEvent.Phase.START)LevelClock.live.begin();
        else LevelClock.live.end();
    }
    @SubscribeEvent public static void stop(ServerStoppedEvent e){if(Workbench.enabled())LevelClock.live.reset();}

    static final class Feedback implements CommandSource {
        final List<String> rows=new ArrayList<>();
        boolean partial;
        @Override public void m_213846_(Component message){
            String value=message.getString();
            if(rows.size()==64){partial=true;return;}
            if(value.length()>2048){partial=true;value=value.substring(0,2048);}
            rows.add(value);
        }
        @Override public boolean m_6999_(){return true;}
        @Override public boolean m_7028_(){return true;}
        @Override public boolean m_6102_(){return false;}
    }
    static JsonObject command(MinecraftServer server,ServerPlayer player,JsonObject a){
        String line=str(a,"text");
        if(line.isBlank()||line.length()>32767||line.chars().anyMatch(Character::isISOControl))throw fail("bad_command");
        String as=a.has("as")?str(a,"as"):"console";
        var caller=switch(as){
            case "console" -> server.m_129893_();
            case "player" -> {if(player==null)throw fail("no_local_player");yield player.m_20203_();}
            default -> throw fail("bad_caller");
        };
        var feedback=new Feedback();
        var request=UUID.randomUUID().toString();
        int value;
        try{value=CoreSurface.command(server,caller.m_165484_(feedback),line);}
        catch(RuntimeException e){throw uncertain();}
        var out=obj("source","server.commands","as",as,"request",request,"sent",true,
            "value",value,"messages",feedback.rows,"partial",feedback.partial);
        Events.live.add("control.command","server","host",obj("request",request,"value",value,"as",as));
        return out;
    }
    static CompletableFuture<JsonObject> reload(CompletableFuture<Void> task,String scope){
        var id=UUID.randomUUID().toString();
        return task.handle((ignored,error)->{
            if(error!=null){
                Events.live.add("reload.failed",scope,"host",obj("request",id));
                throw new Fault("reload_failed",true);
            }
            var data=obj("request",id,"side",scope,"completed",true,"hostReload",changes.incrementAndGet(),
                "verified",false);
            Events.live.add("reload.complete",scope,"host",data);
            return data;
        });
    }
    static CompletableFuture<JsonObject> start(MinecraftServer server,ServerPlayer player,String op,JsonObject a){
        if(!server.m_130010_())throw fail("server_stopping");
        return switch(op){
            case "control.speed" -> LevelClock.live.control(op,a,RegionClock.select(server,player,a));
            case "control.command" -> CompletableFuture.completedFuture(command(server,player,a));
            case "control.data" -> reload(CoreSurface.reloadSelected(server),"server");
            default -> LevelClock.live.control(op,a);
        };
    }
    // Waiting here must never block the owner thread which completes the reload or step.
    static JsonElement await(CompletableFuture<JsonObject> future){
        try{return future.get(90,TimeUnit.SECONDS);}
        catch(ExecutionException e){
            if(e.getCause() instanceof Fault f)throw f;
            throw uncertain();
        }catch(InterruptedException|TimeoutException e){throw new Fault("control_timeout",true);}
    }
}
