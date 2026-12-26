package dev.mcbench;
// Static Forge 1.20.1 probes, caller supplies a freshly checked BE.
import java.util.Objects;
import java.util.function.Function;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.registries.ForgeRegistries;

final class CapsSurface {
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

    record Port(int index, CoreSurface.Stack stack, int limit) {}
    static Port item(BlockEntity be, Direction face, int index) {
        return access(be, ForgeCapabilities.ITEM_HANDLER, face, h -> {
            Objects.checkIndex(index, h.getSlots());
            return new Port(index, CoreSurface.stack(h.getStackInSlot(index)), h.getSlotLimit(index));
        });
    }
    record Insert(int requested, int accepted, CoreSurface.Stack remainder) {}
    static Insert simulateInsert(IItemHandler handler, int index, ItemStack offered) {
        Objects.checkIndex(index, handler.getSlots());
        if (offered.m_41619_()) throw new IllegalArgumentException("empty_stack");
        int count = offered.m_41613_();
        ItemStack left = handler.insertItem(index, offered.m_41777_(), true);
        int accepted = count - left.m_41613_();
        if (accepted < 0 || accepted > count) throw new IllegalStateException("invalid_remainder");
        return new Insert(count, accepted, CoreSurface.stack(left));
    }
    static CoreSurface.Stack simulateExtract(IItemHandler handler, int index, int count) {
        Objects.checkIndex(index, handler.getSlots());
        if (count <= 0) throw new IllegalArgumentException("invalid_count");
        return CoreSurface.stack(handler.extractItem(index, count, true));
    }
    record Tank(int index, String fluid, int amount, int capacity) {}
    static Tank fluid(BlockEntity be, Direction face, int index) {
        return access(be, ForgeCapabilities.FLUID_HANDLER, face, h -> {
            Objects.checkIndex(index, h.getTanks());
            var fluid = h.getFluidInTank(index);
            var key = fluid.isEmpty() ? null : Objects.requireNonNull(
                ForgeRegistries.FLUIDS.getKey(fluid.getFluid())).toString();
            return new Tank(index, key, fluid.getAmount(), h.getTankCapacity(index));
        });
    }
    static int simulateFill(IFluidHandler h, FluidStack stack) {
        return h.fill(stack.copy(), IFluidHandler.FluidAction.SIMULATE);
    }
    static int simulateDrain(IFluidHandler h, FluidStack stack) {
        return h.drain(stack.copy(), IFluidHandler.FluidAction.SIMULATE).getAmount();
    }
    record FE(int stored, int capacity, boolean canReceive, boolean canExtract) {}
    static FE energy(IEnergyStorage h) {
        return new FE(h.getEnergyStored(), h.getMaxEnergyStored(), h.canReceive(), h.canExtract());
    }
    static int simulateEnergy(IEnergyStorage h,String action,int amount) {
        if (amount<=0) throw new IllegalArgumentException("bad_amount");
        return switch (action) {
            case "receive" -> h.receiveEnergy(amount,true);
            case "extract" -> h.extractEnergy(amount,true);
            default -> throw new IllegalArgumentException("unsupported");
        };
    }
    static FE energy(BlockEntity be, Direction face) {
        return access(be, ForgeCapabilities.ENERGY, face, CapsSurface::energy);
    }
}
