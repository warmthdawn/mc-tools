package dev.mcbench.mixin;

import dev.mcbench.RegionClock;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value=Level.class,remap=false,priority=900)
abstract class TickerMixin implements RegionClock.Access {
    @Unique private boolean mcbench$observed;
    @Unique private Thread mcbench$owner;
    @Unique private BlockPos mcbench$pos;
    @Unique private long mcbench$time;

    @Redirect(method="m_46463_()V",at=@At(value="INVOKE",
        target="Lnet/minecraft/world/level/block/entity/TickingBlockEntity;m_142224_()V"),require=0,remap=false)
    private void mcbench$naturalTick(TickingBlockEntity ticker){
        mcbench$observed=true;
        RegionClock.dispatch((Level)(Object)this,ticker);
    }
    @Override public boolean mcbench$seenTick(){return mcbench$observed;}
    @Override public boolean mcbench$tickingAt(BlockPos pos){
        return mcbench$owner==Thread.currentThread()&&mcbench$pos.equals(pos);
    }
    @Override public void mcbench$localTick(TickingBlockEntity ticker,long time){
        if(mcbench$owner!=null)throw new IllegalStateException("recursive tick");
        mcbench$time=time;
        mcbench$pos=ticker.m_142689_();
        mcbench$owner=Thread.currentThread();
        try{ticker.m_142224_();}
        finally{mcbench$owner=null;mcbench$pos=null;}
    }
    // Only the synchronous call tree of a selected ticker sees this value.
    // The saved clock, day cycle and other threads are never modified.
    @Inject(method="m_46467_()J",at=@At("HEAD"),cancellable=true,remap=false)
    private void mcbench$readTime(CallbackInfoReturnable<Long> result){
        if(mcbench$owner!=null && mcbench$owner==Thread.currentThread())result.setReturnValue(mcbench$time);
    }
}
