package dev.mcbench;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

final class CoreSurface {
    // These projected values never expose a live game object to a JS caller.
    record Stack(String id, int count) {}

    static Stack stack(ItemStack v) {
        if (v.m_41619_()) return new Stack(null, 0); // isEmpty
        var key = ForgeRegistries.ITEMS.getKey(v.m_41720_());
        return new Stack(Objects.requireNonNull(key).toString(), v.m_41613_());
    }

    // The existing pack selection only. A future completing isn't a recipe assertion.
    static CompletableFuture<Void> reloadSelected(MinecraftServer server) {
        return server.m_129861_(List.copyOf(server.m_129891_().m_10523_()));
    }

    static int command(MinecraftServer server, CommandSourceStack caller, String command) {
        return server.m_129892_().m_230957_(caller, command);
    }
}
