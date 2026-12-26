package dev.mcbench;

import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.LongSupplier;
import com.google.gson.JsonObject;
import static dev.mcbench.Wire.*;

// Only the owning server thread manipulates this gate. All dimensions share one decision per tick.
public final class LevelClock {
    static final LevelClock live=new LevelClock(System::nanoTime);
    private final LongSupplier now;
    private long deadline,simulated,from;
    private int remaining;
    private boolean observed,inTick,levelSeen,allow=true;
    private String owner;
    private CompletableFuture<JsonObject> pending;
    LevelClock(LongSupplier now){this.now=now;}

    public static boolean skipLevel(){return live.visit();}
    boolean visit(){
        if(!inTick)return false;
        observed=true;levelSeen=true;
        return !allow;
    }
    void begin(){
        expire();
        inTick=true;levelSeen=false;
        allow=owner==null||remaining>0;
    }
    void end(){
        inTick=false;
        if(!levelSeen||!allow)return;
        simulated++;
        if(pending!=null && --remaining==0){
            var future=pending;
            pending=null;
            var result=status();
            result.addProperty("from",from);
            result.addProperty("advanced",simulated-from);
            future.complete(result);
        }
    }
    private void clear(String reason){
        owner=null;remaining=0;
        if(pending!=null)pending.completeExceptionally(new Fault(reason,true));
        pending=null;
    }
    void reset(){
        clear("world_changed");
        inTick=observed=levelSeen=false;
        allow=true;simulated=0;
    }
    private void expire(){
        if(owner!=null&&now.getAsLong()-deadline>=0)clear("lease_expired");
    }
    JsonObject status(){
        expire();
        return obj("scope","server.levels","available",observed,"paused",owner!=null,"simulated",simulated,
            "remaining",remaining,"leaseMs",owner==null?0:Math.max(0,(deadline-now.getAsLong())/1_000_000));
    }
    CompletableFuture<JsonObject> control(String op,JsonObject a){
        expire();
        if(op.equals("control.status"))return CompletableFuture.completedFuture(status());
        if(!observed)throw fail("clock_unavailable");
        boolean paused=owner!=null;
        if(paused && (!a.has("lease")||!owner.equals(str(a,"lease"))))throw fail("pause_owned");
        if(!paused&&(!op.equals("control.pause")||a.has("lease")))throw fail("lease_expired");
        switch(op){
            case "control.pause" -> {
                int seconds=a.has("seconds")?num(a.get("seconds")):60;
                if(seconds<1||seconds>600)throw fail("bad_seconds");
                if(owner==null)owner=UUID.randomUUID().toString();
                deadline=now.getAsLong()+seconds*1_000_000_000L;
            }
            case "control.resume" -> clear("resumed");
            case "control.step" -> {
                if(pending!=null)throw fail("step_in_progress");
                int count=a.has("ticks")?num(a.get("ticks")):1;
                if(count<1||count>200)throw fail("bad_ticks");
                if(deadline-now.getAsLong()<count*50_000_000L)throw fail("lease_too_short");
                from=simulated;remaining=count;
                pending=new CompletableFuture<>();
                return pending;
            }
            default -> throw fail("unsupported");
        }
        var result=status();
        result.addProperty("wasPaused",paused);
        if(owner!=null)result.addProperty("lease",owner);
        return CompletableFuture.completedFuture(result);
    }
}
