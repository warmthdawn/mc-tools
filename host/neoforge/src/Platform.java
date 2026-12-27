package dev.mcbench;

import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

final class Platform {
    static final String LOADER="neoforge", MINECRAFT="1.21.1";
    static Recipe<?> recipe(RecipeManager manager,ResourceLocation id){
        return manager.byKey(id).map(RecipeHolder::value).orElse(null);
    }
    static ResourceLocation backingId(Object value){return value instanceof RecipeHolder<?> h?h.id():null;}
    static CompoundTag itemData(ItemStack stack,RegistryAccess access){
        if(stack.isComponentsPatchEmpty())return null;
        if(access==null){
            var server=ServerLifecycleHooks.getCurrentServer();
            access=server!=null?server.registryAccess():RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        }
        return (CompoundTag)DataComponentPatch.CODEC.encodeStart(
            access.createSerializationContext(NbtOps.INSTANCE),stack.getComponentsPatch()).getOrThrow();
    }
    static CompoundTag blockData(BlockEntity be){
        return be.saveWithoutMetadata(be.getLevel().registryAccess());
    }
    static int command(MinecraftServer server,CommandSourceStack caller,String line){
        // The command API now reports results to the CommandSourceStack callback.
        int[] value={0};
        server.getCommands().performPrefixedCommand(caller.withCallback((ok,n)->{if(ok)value[0]+=n;}),line);
        return value[0];
    }
}
