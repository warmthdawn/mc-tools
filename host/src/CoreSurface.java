package dev.mcbench;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraftforge.registries.ForgeRegistries;

final class CoreSurface {
    // These projected values never expose a live game object to a JS caller.
    record Stack(String id, int count) {}
    record Recipe(String id, String type) {}
    record Cooking(Recipe recipe, int duration, Stack declaredResult) {}

    static Stack stack(ItemStack v) {
        if (v.m_41619_()) return new Stack(null, 0); // isEmpty
        var key = ForgeRegistries.ITEMS.getKey(v.m_41720_());
        return new Stack(Objects.requireNonNull(key).toString(), v.m_41613_());
    }

    static boolean has(MinecraftServer server, String id) {
        var key = Objects.requireNonNull(ResourceLocation.m_135820_(id));
        return server.m_129894_().m_44043_(key).isPresent();
    }

    // Server's applied recipe, regardless of which pack, mod or script supplied it.
    // Reading the advertised result does not run a furnace or establish authorship.
    static Cooking cooking(MinecraftServer server, String id) {
        var key = Objects.requireNonNull(ResourceLocation.m_135820_(id));
        var raw = server.m_129894_().m_44043_(key).orElseThrow();
        if (!(raw instanceof AbstractCookingRecipe r))
            throw new UnsupportedOperationException("unsupported_cooking_recipe");
        var type = Objects.requireNonNull(ForgeRegistries.RECIPE_TYPES.getKey(r.m_6671_()));
        return new Cooking(new Recipe(r.m_6423_().toString(),type.toString()), r.m_43753_(),
            stack(r.m_8043_(server.m_206579_())));
    }

    // The existing pack selection only. A future completing isn't a recipe assertion.
    static CompletableFuture<Void> reloadSelected(MinecraftServer server) {
        return server.m_129861_(List.copyOf(server.m_129891_().m_10523_()));
    }

    static int command(MinecraftServer server, CommandSourceStack caller, String command) {
        return server.m_129892_().m_230957_(caller, command);
    }
}
