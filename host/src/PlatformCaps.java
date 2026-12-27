package dev.mcbench;

import java.util.function.Function;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.Capability;

final class PlatformCaps {
    // The protocol requires an explicit face. Only "unsided" translates to null.
    // A null face is never tried automatically after another lookup fails.
    static <T,R> R access(BlockEntity be, Capability<T> cap, Direction face, Function<T,R> read) {
        WorldSurface.preflight(be);
        var found = be.getCapability(cap, face);
        var handler = found.resolve().orElseThrow(() -> new IllegalStateException("absent"));
        R value = read.apply(handler);
        if (!found.isPresent() || be.m_58901_()) throw new IllegalStateException("stale_cap");
        return value;
    }

}
