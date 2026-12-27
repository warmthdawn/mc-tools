package dev.mcbench;

import java.util.function.Supplier;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;

final class PlatformClient {
    static boolean reach(Player p,BlockPos pos){return p.canReach(pos,0);}
    static boolean reach(Player p,Entity entity){return p.canReach(entity,0);}
    static boolean customName(ItemStack stack){return stack.m_41788_();}
    static CompoundTag shared(ItemStack stack){return stack.getShareTag();}
    static String identity(ItemStack stack,CompoundTag share){return stack.m_41739_(new CompoundTag()).toString();}
    static void scroll(Screen s,double x,double y,int n,Supplier<Screen> current){
        if(!MinecraftForge.EVENT_BUS.post(new ScreenEvent.MouseScrolled.Pre(s,x,y,n))
            && current.get()==s && !s.m_6050_(x,y,n))
            MinecraftForge.EVENT_BUS.post(new ScreenEvent.MouseScrolled.Post(s,x,y,n));
    }
}
