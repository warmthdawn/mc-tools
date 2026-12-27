package dev.mcbench;

import java.util.function.Supplier;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;

final class PlatformClient {
    static boolean reach(Player p,BlockPos pos){return p.canInteractWithBlock(pos,0);}
    static boolean reach(Player p,Entity entity){return p.canInteractWithEntity(entity,0);}
    static boolean customName(ItemStack stack){return stack.has(DataComponents.CUSTOM_NAME);}
    static CompoundTag shared(ItemStack stack){return Platform.itemData(stack,null);}
    static String identity(ItemStack stack,CompoundTag share){return share==null?"":share.toString();}
    static void scroll(Screen s,double x,double y,int n,Supplier<Screen> current){
        if(!NeoForge.EVENT_BUS.post(new ScreenEvent.MouseScrolled.Pre(s,x,y,0,n)).isCanceled()
            && current.get()==s && !s.mouseScrolled(x,y,0,n))
            NeoForge.EVENT_BUS.post(new ScreenEvent.MouseScrolled.Post(s,x,y,0,n));
    }
}
