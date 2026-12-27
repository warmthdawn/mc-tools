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
    @Shadow protected long f_129726_; // nextTickTime
    @Shadow private long f_129727_; // delayedTasksMaxNextTickTime

    // Keep the normal task pump, entire server tick and profiler. Do not accumulate a
    // future deadline that would make the server sleep for the skipped time at the end.
    @Inject(method="m_130011_()V",at=@At(value="INVOKE",
        target="Lnet/minecraft/server/MinecraftServer;m_130012_()V"),require=0,remap=false)
    private void mcbench$wait(CallbackInfo callback){
        int interval=LevelClock.interval();
        if(interval>0){
            long scheduled=f_129726_-50L+interval;
            f_129727_=f_129726_=Math.max(scheduled,Util.m_137550_());
        }
    }
}
