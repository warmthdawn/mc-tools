package dev.mcbench;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@EventBusSubscriber(modid="mcbench")
public final class PlatformEvents {
    @SubscribeEvent public static void pickup(ItemEntityPickupEvent.Post e){
        var picked=e.getOriginalStack();
        picked.shrink(e.getCurrentStack().getCount());
        if(!picked.isEmpty())GameEvents.item("item.pickup",e.getPlayer(),picked);
    }
    @SubscribeEvent public static void player(PlayerTickEvent.Post e){GameEvents.tick(e.getEntity());}
    @SubscribeEvent public static void begin(ServerTickEvent.Pre e){Controls.tick(e.getServer(),true);}
    @SubscribeEvent public static void end(ServerTickEvent.Post e){Controls.tick(e.getServer(),false);}
    @EventBusSubscriber(modid="mcbench",value=Dist.CLIENT)
    public static final class Client {
        @SubscribeEvent public static void client(ClientTickEvent.Post e){Workbench.Client.tick();}
    }
}
