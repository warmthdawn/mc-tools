package dev.mcbench.mixin;

import dev.mcbench.MenuReceipt;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=ServerboundContainerClickPacket.class,remap=false)
abstract class MenuClickMixin {
    @Unique private MenuReceipt mcbench$receipt;

    @Inject(method="<init>(IIIILnet/minecraft/world/inventory/ClickType;Lnet/minecraft/world/item/ItemStack;Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;)V",
        at=@At("RETURN"),require=0,remap=false)
    private void mcbench$sent(CallbackInfo callback){
        mcbench$receipt=MenuReceipt.bind((ServerboundContainerClickPacket)(Object)this);
    }
    @Inject(method="m_5797_(Lnet/minecraft/network/protocol/game/ServerGamePacketListener;)V",
        at=@At("HEAD"),require=0,remap=false)
    private void mcbench$before(ServerGamePacketListener listener,CallbackInfo callback){
        if(mcbench$receipt!=null)mcbench$receipt.observe(listener,false);
    }
    @Inject(method="m_5797_(Lnet/minecraft/network/protocol/game/ServerGamePacketListener;)V",
        at=@At("RETURN"),require=0,remap=false)
    private void mcbench$after(ServerGamePacketListener listener,CallbackInfo callback){
        if(mcbench$receipt!=null)mcbench$receipt.observe(listener,true);
    }
}
