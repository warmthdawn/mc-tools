package dev.mcbench;

import com.google.gson.JsonObject;
import java.util.*;
import net.minecraft.core.BlockPos;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import static dev.mcbench.Wire.*;

// The game's own ticker loop selects the block entities (including its chunk checks).
// Replay whole passes in that order so adjacent machines can exchange material.
public final class RegionClock implements LevelClock.Region {
    public interface Access {
        void mcbench$localTick(TickingBlockEntity ticker,long time);
        boolean mcbench$seenTick();
        boolean mcbench$tickingAt(BlockPos pos);
    }
    /** For optional machine adapters. Never changes the system clock. */
    public static boolean accelerated(Level level,BlockPos pos){
        if(!(level instanceof ServerLevel world)||!world.m_7654_().m_18695_())return false;
        return LevelClock.live.acceleratedWorld()||world instanceof Access access&&access.mcbench$tickingAt(pos);
    }
    /** Startup adapters can adjust an existing interval without changing the method's control flow. */
    public static long interval(long normal,Level level,BlockPos pos){
        return accelerated(level,pos)?0L:normal;
    }
    private record Target(BlockPos pos,BlockEntity owner,TickingBlockEntity ticker){}
    private final ServerLevel level;
    private final Access access;
    private final List<Target> targets=new ArrayList<>();
    private final BlockPos center;
    private final int radius;
    private long offset,calls;
    private boolean overflow;
    private JsonObject failure;

    private static BlockEntity current(ServerLevel level,BlockPos pos){
        var chunk=level.m_7726_().m_7131_(pos.m_123341_()>>4,pos.m_123343_()>>4);
        if(chunk==null||!level.m_220393_(pos))return null;
        var be=chunk.m_62954_().get(pos);
        return be==null||be.m_58901_()?null:be;
    }
    private RegionClock(ServerLevel level,JsonObject a){
        this.level=level;
        if(!(level instanceof Access installed)||!installed.mcbench$seenTick())throw fail("region_clock_unavailable");
        access=installed;
        center=ServerViews.pos(a.get("center"));
        radius=num(a.get("radius"));
        if(radius<0||radius>32)throw fail("bad_radius");
        BlockPos min=center.m_7918_(-radius,-radius,-radius),max=center.m_7918_(radius,radius,radius);
        if(!level.m_46739_(center)||!level.m_46739_(min)||!level.m_46739_(max))throw fail("outside_world");
        for(int x=min.m_123341_()>>4;x<=max.m_123341_()>>4;x++)
            for(int z=min.m_123343_()>>4;z<=max.m_123343_()>>4;z++)
                if(level.m_7726_().m_7131_(x,z)==null)throw fail("unloaded");
    }
    static RegionClock select(MinecraftServer server,ServerPlayer player,JsonObject a){
        if(!a.has("center")&&!a.has("radius")&&!a.has("dimension"))return null;
        if(!a.has("center")||!a.has("radius"))throw fail("bad_region");
        ServerLevel level=player==null?server.m_129783_():player.m_284548_();
        if(a.has("dimension")){
            var wanted=GameQueries.id(a,"dimension");
            if(player!=null&&!level.m_46472_().m_135782_().equals(wanted))throw fail("wrong_dimension");
            level=null;
            for(var world:server.m_129785_())if(world.m_46472_().m_135782_().equals(wanted)){level=world;break;}
            if(level==null)throw fail("unknown_dimension");
        }
        return new RegionClock(level,a);
    }
    public boolean sameArea(LevelClock.Region other){
        return other instanceof RegionClock r && level==r.level && center.equals(r.center) && radius==r.radius;
    }
    public JsonObject describe(){
        var info=obj("scope","block_entities","dimension",level.m_46472_().m_135782_().toString(),
            "center",ServerViews.xyz(center),"radius",radius,"tickers",targets.size(),"extraRounds",offset,"extraCalls",calls);
        if(failure!=null)info.add("failure",failure);
        return info;
    }
    public void begin(){targets.clear();overflow=false;}
    private boolean contains(BlockPos p){
        return Math.abs((long)p.m_123341_()-center.m_123341_())<=radius
            && Math.abs((long)p.m_123342_()-center.m_123342_())<=radius
            && Math.abs((long)p.m_123343_()-center.m_123343_())<=radius;
    }
    public static void dispatch(Level world,TickingBlockEntity ticker){
        if(LevelClock.live.ticking() instanceof RegionClock r && world==r.level){
            var pos=ticker.m_142689_();
            if(r.contains(pos)){
                var owner=current(r.level,pos);
                if(owner!=null){
                    if(r.targets.size()>=512)r.overflow=true;
                    else r.targets.add(new Target(pos.m_7949_(),owner,ticker));
                    r.access.mcbench$localTick(ticker,world.m_46467_()+r.offset);
                    return;
                }
            }
        }
        ticker.m_142224_();
    }
    public String end(int rate){
        if(overflow)return "too_many_tickers";
        if(targets.isEmpty())return null;
        long time=level.m_46467_(),start=System.nanoTime();
        for(int i=1;i<rate;i++){
            ++offset;
            for(var t:targets){
                try{
                    if(t.ticker.m_142220_()||!t.pos.equals(t.ticker.m_142689_())||current(level,t.pos)!=t.owner)continue;
                    access.mcbench$localTick(t.ticker,time+offset);
                    calls++;
                }catch(RuntimeException|LinkageError e){
                    LogUtils.getLogger().error("Stopping extra block ticks at {}",t.pos,e);
                    failure=obj("pos",ServerViews.xyz(t.pos),"type",e.getClass().getName(),"message",e.getMessage());
                    return "ticker_failed";
                }
                if((calls&31)==0&&System.nanoTime()-start>50_000_000L)return "tick_budget_exceeded";
            }
            if(System.nanoTime()-start>50_000_000L)return "tick_budget_exceeded";
        }
        return null;
    }
}
