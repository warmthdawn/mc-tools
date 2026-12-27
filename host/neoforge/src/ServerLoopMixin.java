package dev.mcbench.mixin;

import dev.mcbench.LevelClock;
import net.minecraft.Util;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=MinecraftServer.class,remap=false)
abstract class ServerLoopMixin {
    @Shadow protected long nextTickTimeNanos;
    @Shadow private long delayedTasksMaxNextTickTimeNanos;
    @Inject(method="runServer()V",at=@At(value="INVOKE",
        target="Lnet/minecraft/server/MinecraftServer;waitUntilNextTick()V"),require=0,remap=false)
    private void mcbench$wait(CallbackInfo callback){
        int interval=LevelClock.interval();
        if(interval<=0)return;
        var rate=((MinecraftServer)(Object)this).tickRateManager();
        if(rate.isSprinting())return;
        long nanos=rate.nanosecondsPerTick();
        long scheduled=nextTickTimeNanos-nanos+nanos*interval/50L;
        delayedTasksMaxNextTickTimeNanos=nextTickTimeNanos=Math.max(scheduled,Util.getNanos());
    }
}
