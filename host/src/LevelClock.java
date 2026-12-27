package dev.mcbench;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;
import com.google.gson.JsonObject;
import static dev.mcbench.Wire.*;

// Only the owning server thread manipulates this gate. All dimensions share one decision per tick.
public final class LevelClock {
    static final LevelClock live=new LevelClock(System::nanoTime);
    interface Region {
        void begin();
        String end(int rate);
        JsonObject describe();
        boolean sameArea(Region other);
    }
    private final LongSupplier now;
    private long deadline,simulated,from,started,baseline;
    private int remaining,rate=1,carry;
    private boolean observed,inTick,levelSeen,allow=true,countTick,waitHook,ranTick;
    private String owner;
    private Region region;
    private volatile Region ticking;
    private JsonObject last;
    private CompletableFuture<JsonObject> pending;
    LevelClock(LongSupplier now){this.now=now;}

    public static boolean skipLevel(){return live.visit();}
    public static int interval(){return live.beforeWait();}
    Region ticking(){return ticking;}
    boolean acceleratedWorld(){return inTick&&levelSeen&&allow&&region==null&&rate>1;}
    boolean visit(){
        if(!inTick)return false;
        observed=true;levelSeen=true;
        return !allow;
    }
    void begin(){
        expire();
        inTick=true;levelSeen=false;
        countTick=pending!=null;
        allow=rate>0||countTick;
        ticking=region;
        if(ticking!=null)ticking.begin();
    }
    void end(){
        inTick=false;
        ranTick=levelSeen;
        var local=ticking;
        ticking=null;
        if(!levelSeen||!allow)return;
        simulated++;
        if(local!=null&&local==region){
            String error=local.end(rate);
            if(error!=null)clear(error);
        }
        if(countTick&&pending!=null && --remaining==0){
            var future=pending;
            pending=null;
            var result=status();
            result.addProperty("from",from);
            result.addProperty("advanced",simulated-from);
            future.complete(result);
        }
    }
    // Return -1 to leave vanilla scheduling completely untouched. Spread fractional
    // milliseconds (e.g. 12/13 ms at 4x) over the requested number of ticks.
    int beforeWait(){
        waitHook=true;
        boolean progressed=ranTick;
        ranTick=false;
        if(owner==null)return -1;
        expire();
        if(!progressed||region!=null||rate<=1)return -1;
        carry+=50;
        int delay=carry/rate;
        carry%=rate;
        return delay;
    }
    private void clear(String reason){
        if(rate>1){
            last=stats();
            last.addProperty("reason",reason);
        }
        owner=null;remaining=carry=0;rate=1;
        region=ticking=null;
        if(pending!=null)pending.completeExceptionally(new Fault(reason,true));
        pending=null;
    }
    void reset(){
        clear("world_changed");
        inTick=observed=levelSeen=waitHook=ranTick=countTick=false;
        allow=true;simulated=0;last=null;
    }
    private void expire(){
        if(owner!=null&&now.getAsLong()-deadline>=0)clear("lease_expired");
    }
    private JsonObject stats(){
        long elapsed=Math.max(0,now.getAsLong()-started),ticks=simulated-baseline;
        var info=obj("rate",rate,"worldRate",region==null?rate:1,
            "elapsedMs",elapsed/1_000_000.0,"worldTicks",ticks,
            "worldTps",elapsed==0?0.0:ticks*1_000_000_000.0/elapsed);
        if(region!=null)info.add("region",region.describe());
        return info;
    }
    JsonObject status(){
        expire();
        var row=obj("scope","server.levels","available",observed,"paused",rate==0,"simulated",simulated,
            "remaining",remaining,"leaseMs",owner==null?0:Math.max(0,(deadline-now.getAsLong())/1_000_000),
            "rate",rate,"worldSpeedAvailable",observed&&waitHook);
        if(rate>1)row.add("speed",stats());
        else if(last!=null)row.add("lastSpeed",last);
        return row;
    }
    CompletableFuture<JsonObject> control(String op,JsonObject a){return control(op,a,null);}
    CompletableFuture<JsonObject> control(String op,JsonObject a,Region area){
        expire();
        if(op.equals("control.status"))return CompletableFuture.completedFuture(status());
        if(!observed)throw fail("clock_unavailable");
        boolean paused=rate==0;
        if(owner!=null&&(!a.has("lease")||!owner.equals(str(a,"lease"))))throw fail(paused?"pause_owned":"speed_owned");
        if(owner==null&&(a.has("lease")||!op.equals("control.pause")&&!op.equals("control.speed")))throw fail("lease_expired");
        switch(op){
            case "control.pause","control.speed" -> {
                int seconds=a.has("seconds")?num(a.get("seconds")):60;
                if(seconds<1||seconds>600)throw fail("bad_seconds");
                boolean speeding=op.equals("control.speed");
                int requested=speeding?num(a.get("rate")):0;
                if(speeding&&(requested<2||requested>32))throw fail("bad_rate");
                if(speeding&&area==null&&!waitHook)throw fail("speed_unavailable");
                if(speeding&&pending!=null)throw fail("step_in_progress");
                if(owner==null)owner=UUID.randomUUID().toString();
                if(rate!=requested||!(region==area||region!=null&&region.sameArea(area))){
                    if(rate>1){last=stats();last.addProperty("reason","changed");}
                    rate=requested;region=area;carry=0;baseline=simulated;started=now.getAsLong();
                }
                deadline=now.getAsLong()+seconds*1_000_000_000L;
            }
            case "control.resume" -> clear("resumed");
            case "control.step" -> {
                if(!paused)throw fail("not_paused");
                if(pending!=null)throw fail("step_in_progress");
                int count=a.has("ticks")?num(a.get("ticks")):1;
                if(count<1||count>200)throw fail("bad_ticks");
                if(deadline-now.getAsLong()<count*50_000_000L)throw fail("lease_too_short");
                from=simulated+(inTick&&allow?1:0);remaining=count;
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
