package dev.mcbenchgtlcore.mixin;

import com.gregtechceu.gtceu.api.machine.MetaMachine;
import dev.mcbench.RegionClock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Slice;

// GTLCore overwrites MetaMachine.serverTick and rejects another invocation
// within 40 wall-clock milliseconds. Keep its actual implementation, including
// suspension and startup budgets. Only adjust that interval during a host tick.
@Mixin(value=MetaMachine.class,remap=false,priority=1100)
abstract class MachineIntervalMixin {
    private static final String mcbench$last="Lcom/gregtechceu/gtceu/api/machine/MetaMachine;gtlcore$lastExecutionTime:J";
    // A second 40L further down is the interval for the timing statistics.
    // Match the comparison between GETFIELD and PUTFIELD only.
    @ModifyConstant(method="serverTick()V",constant=@Constant(longValue=40L,ordinal=0),remap=false,require=0,allow=1,
        slice=@Slice(from=@At(value="FIELD",target=mcbench$last,opcode=180),to=@At(value="FIELD",target=mcbench$last,opcode=181)))
    private long mcbench$interval(long original){
        MetaMachine machine=(MetaMachine)(Object)this;
        return RegionClock.accelerated(machine.getLevel(),machine.getPos())?0L:original;
    }
}
