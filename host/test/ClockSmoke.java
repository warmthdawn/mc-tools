package dev.mcbench;
import static dev.mcbench.Wire.*;
import java.util.concurrent.atomic.AtomicLong;

public final class ClockSmoke {
    static void tick(LevelClock clock,boolean skip){
        clock.begin();
        for(int d=0;d<3;d++)if(clock.visit()!=skip)throw new AssertionError("dimension "+d);
        clock.end();
    }
    public static void main(String[] args){
        AtomicLong time=new AtomicLong();
        LevelClock clock=new LevelClock(time::get);
        tick(clock,false);
        try{clock.control("control.speed",obj("rate",4));throw new AssertionError();}
        catch(Fault e){if(!"speed_unavailable".equals(e.getMessage()))throw e;}
        if(clock.beforeWait()!=-1)throw new AssertionError();
        String speed=str(clock.control("control.speed",obj("rate",4,"seconds",2)).join(),"lease");
        int ms=0;
        for(int i=0;i<80;i++){tick(clock,false);ms+=clock.beforeWait();}
        if(ms!=1000||clock.status().get("paused").getAsBoolean())throw new AssertionError(clock.status());
        try{clock.control("control.speed",obj("rate",8));throw new AssertionError();}
        catch(Fault e){if(!"speed_owned".equals(e.getMessage()))throw e;}
        clock.control("control.speed",obj("rate",8,"lease",speed,"seconds",2));
        tick(clock,false);
        if(clock.beforeWait()!=6)throw new AssertionError();
        time.set(2_000_000_000L);
        tick(clock,false);
        if(clock.beforeWait()!=-1||num(clock.status().get("rate"))!=1)throw new AssertionError();
        if(!"lease_expired".equals(str(clock.status().getAsJsonObject("lastSpeed"),"reason")))throw new AssertionError();
        class Zone implements LevelClock.Region {
            int calls;
            public void begin(){}
            public String end(int rate){calls+=rate-1;return null;}
            public com.google.gson.JsonObject describe(){return obj("extraCalls",calls);}
            public boolean sameArea(LevelClock.Region other){return this==other;}
        }
        Zone zone=new Zone();
        var r=clock.control("control.speed",obj("rate",4),zone).join();
        for(int i=0;i<10;i++){tick(clock,false);if(clock.beforeWait()!=-1)throw new AssertionError();}
        if(zone.calls!=30)throw new AssertionError();
        clock.control("control.resume",obj("lease",str(r,"lease")));
        tick(clock,false);
        if(zone.calls!=30||clock.beforeWait()!=-1)throw new AssertionError();
        var hold=clock.control("control.pause",obj("seconds",4)).join();
        String lease=str(hold,"lease");
        tick(clock,true);
        try{clock.control("control.resume",obj("lease","other"));throw new AssertionError();}
        catch(Fault e){if(!"pause_owned".equals(e.getMessage()))throw e;}
        var result=clock.control("control.step",obj("ticks",2,"lease",lease));
        tick(clock,false);
        if(result.isDone())throw new AssertionError();
        tick(clock,false);
        if(!result.isDone()||num(result.join().get("advanced"))!=2)throw new AssertionError();
        tick(clock,true);
        time.addAndGet(5_000_000_000L);
        tick(clock,false);
        if(clock.status().get("paused").getAsBoolean())throw new AssertionError();
        clock.reset();
        if(clock.status().get("available").getAsBoolean())throw new AssertionError();
    }
}
