package dev.mcbench;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid="mcbench")
public final class PlatformEvents {
    @SubscribeEvent public static void pickup(PlayerEvent.ItemPickupEvent e){
        GameEvents.item("item.pickup",e.getEntity(),e.getStack());
    }
    @SubscribeEvent public static void player(TickEvent.PlayerTickEvent e){
        if(e.phase==TickEvent.Phase.END)GameEvents.tick(e.player);
    }
    @SubscribeEvent public static void server(TickEvent.ServerTickEvent e){
        Controls.tick(e.getServer(),e.phase==TickEvent.Phase.START);
    }
    @Mod.EventBusSubscriber(modid="mcbench",value=Dist.CLIENT)
    public static final class Client {
        @SubscribeEvent public static void client(TickEvent.ClientTickEvent e){
            if(e.phase==TickEvent.Phase.END)Workbench.Client.tick();
        }
    }
}
