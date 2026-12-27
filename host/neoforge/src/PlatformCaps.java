package dev.mcbench;

import java.util.function.Function;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.capabilities.BlockCapability;

final class PlatformCaps {
    static <T,R> R access(BlockEntity be,BlockCapability<T,Direction> cap,Direction face,Function<T,R> read){
        WorldSurface.preflight(be);
        var level=be.getLevel();
        if(level==null||!level.hasChunkAt(be.getBlockPos()))throw new IllegalStateException("stale_cap");
        var handler=level.getCapability(cap,be.getBlockPos(),be.getBlockState(),be,face);
        if(handler==null)throw new IllegalStateException("absent");
        R value=read.apply(handler);
        if(be.isRemoved()||be.getLevel()!=level)throw new IllegalStateException("stale_cap");
        return value;
    }
}
