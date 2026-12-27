package dev.mcbench;

import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;

// Forge 1.20.1. Shared code calls this boundary when the data model differs.
final class Platform {
    static final String LOADER="forge", MINECRAFT="1.20.1";
    static Recipe<?> recipe(RecipeManager manager,ResourceLocation id){
        return manager.m_44043_(id).orElse(null);
    }
    static ResourceLocation backingId(Object value){return ((Recipe<?>)value).m_6423_();}
    static CompoundTag itemData(ItemStack stack,RegistryAccess access){return stack.m_41783_();}
    static CompoundTag blockData(BlockEntity be){return be.m_187482_();}
    static int command(MinecraftServer server,CommandSourceStack caller,String line){
        return server.m_129892_().m_230957_(caller,line);
    }
}
