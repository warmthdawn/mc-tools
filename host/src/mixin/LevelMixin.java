package dev.mcbench.mixin;

import dev.mcbench.LevelClock;
import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=ServerLevel.class,remap=false)
abstract class LevelMixin {
    @Inject(method="m_8793_(Ljava/util/function/BooleanSupplier;)V",at=@At("HEAD"),cancellable=true,remap=false)
    private void mcbench$levelTick(BooleanSupplier more,CallbackInfo callback){
        if(LevelClock.skipLevel())callback.cancel();
    }
}
