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
        time.set(5_000_000_000L);
        tick(clock,false);
        if(clock.status().get("paused").getAsBoolean())throw new AssertionError();
        clock.reset();
        if(clock.status().get("available").getAsBoolean())throw new AssertionError();
    }
}
