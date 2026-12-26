package dev.mcbench;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.*;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.server.*;
import net.minecraftforge.eventbus.api.*;
import net.minecraftforge.fml.common.Mod;
import java.util.*;
import static dev.mcbench.Wire.*;

@Mod.EventBusSubscriber(modid="mcbench")
public final class GameEvents {
    private record Hand(String main,int count,String off,int other,int selected){}
    private static final Map<Player,Hand> hands=new WeakHashMap<>();
    static boolean active(Entity actor){
        if(!Workbench.enabled()||actor==null||actor.m_9236_().m_5776_())return false;
        var server=actor.m_9236_().m_7654_();
        return server!=null && (server.m_6982_()||!server.m_6992_());
    }
    private static JsonObject context(Entity actor){
        var level=actor.m_9236_();
        return obj("actor",actor.m_20148_().toString(),"dimension",level.m_46472_().m_135782_().toString(),
            "tick",level.m_46467_());
    }
    @SubscribeEvent public static void started(ServerStartingEvent event){
        if(Workbench.enabled()){hands.clear();Events.live.reset();}
    }
    @SubscribeEvent public static void stopped(ServerStoppedEvent event){
        if(Workbench.enabled()){hands.clear();Events.live.reset();}
    }
    private static void block(String kind,Entity actor,BlockPos pos,BlockState state,boolean cancelled){
        if(!active(actor))return;
        var data=context(actor);
        data.add("pos",JSON.toJsonTree(new int[]{pos.m_123341_(),pos.m_123342_(),pos.m_123343_()}));
        data.addProperty("id",Objects.toString(ForgeRegistries.BLOCKS.getKey(state.m_60734_()),null));
        data.addProperty("cancelled",cancelled);
        Events.live.add(kind,"server","forge",data);
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public static void use(PlayerInteractEvent.RightClickBlock e){
        if(active(e.getEntity()))block("block.use",e.getEntity(),e.getPos(),e.getLevel().m_8055_(e.getPos()),e.isCanceled());
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public static void hit(PlayerInteractEvent.LeftClickBlock e){
        if(active(e.getEntity()))block("block.hit",e.getEntity(),e.getPos(),e.getLevel().m_8055_(e.getPos()),e.isCanceled());
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public static void broken(BlockEvent.BreakEvent e){
        block("block.break",e.getPlayer(),e.getPos(),e.getState(),e.isCanceled());
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public static void placed(BlockEvent.EntityPlaceEvent e){
        block("block.place",e.getEntity(),e.getPos(),e.getPlacedBlock(),e.isCanceled());
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public static void died(LivingDeathEvent e){
        var actor=e.getEntity();
        if(!active(actor))return;
        var data=context(actor);
        data.addProperty("id",Objects.toString(ForgeRegistries.ENTITY_TYPES.getKey(actor.m_6095_()),null));
        data.addProperty("cancelled",e.isCanceled());
        Events.live.add("entity.death","server","forge",data);
    }
    private static void item(String kind,Entity actor,ItemStack stack){
        if(!active(actor))return;
        var data=context(actor);
        data.add("stack",GameQueries.stack(stack));
        Events.live.add(kind,"server","forge",data);
    }
    @SubscribeEvent public static void pickup(PlayerEvent.ItemPickupEvent e){item("item.pickup",e.getEntity(),e.getStack());}
    @SubscribeEvent public static void craft(PlayerEvent.ItemCraftedEvent e){item("item.craft",e.getEntity(),e.getCrafting());}
    @SubscribeEvent public static void smelt(PlayerEvent.ItemSmeltedEvent e){item("item.smelt",e.getEntity(),e.getSmelting());}
    @SubscribeEvent public static void menu(PlayerContainerEvent e){
        if(!active(e.getEntity()))return;
        var data=context(e.getEntity());
        data.addProperty("type",e.getContainer().getClass().getName());
        Events.live.add(e instanceof PlayerContainerEvent.Open?"menu.open":"menu.close","server","forge",data);
    }
    @SubscribeEvent public static void tick(TickEvent.PlayerTickEvent e){
        if(e.phase!=TickEvent.Phase.END||!active(e.player))return;
        var main=e.player.m_21205_();
        var off=e.player.m_21206_();
        var now=new Hand(Objects.toString(ForgeRegistries.ITEMS.getKey(main.m_41720_()),null),main.m_41613_(),
            Objects.toString(ForgeRegistries.ITEMS.getKey(off.m_41720_()),null),off.m_41613_(),e.player.m_150109_().f_35977_);
        var old=hands.put(e.player,now);
        if(old==null||old.equals(now))return;
        var data=context(e.player);
        data.add("before",JSON.toJsonTree(old));
        data.add("after",JSON.toJsonTree(now));
        Events.live.add("player.hands","server","tick.sample",data);
    }
}
