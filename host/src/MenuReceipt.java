package dev.mcbench;

import java.util.List;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;

// A local connection passes the actual packet object to the integrated server.
// Only annotate the packet constructed inside our one client-side click. The
// network thread must never inspect the menu. Don't modify or cancel packets.
public final class MenuReceipt {
    private static final ThreadLocal<MenuReceipt> sending=new ThreadLocal<>();
    private final Thread serverThread=Thread.currentThread();
    private final ServerPlayer player;
    private final AbstractContainerMenu menu;
    private final MenuActions.Signature expected;
    private final int window,slot,button;
    private final ClickType type;
    private boolean bound,started,valid;
    record Result(List<Integer> changed,boolean cursorChanged){}
    private volatile Result result;
    private volatile boolean closed;

    MenuReceipt(ServerPlayer player,MenuActions.Signature expected,int slot,int button,ClickType type){
        this.player=player;this.menu=player.f_36096_;this.expected=expected;
        window=menu.f_38840_;this.slot=slot;this.button=button;this.type=type;
    }
    void send(Runnable action){
        sending.set(this);
        try{action.run();}finally{sending.remove();}
    }
    public static MenuReceipt bind(ServerboundContainerClickPacket packet){
        var r=sending.get();
        if(r==null||r.bound||r.slot!=packet.m_133962_()||r.button!=packet.m_133963_()
            ||r.type!=packet.m_133966_()||r.window!=packet.m_133959_())return null;
        r.bound=true;
        return r;
    }
    public void observe(ServerGamePacketListener listener,boolean after){
        if(closed||serverThread!=Thread.currentThread()||listener!=player.f_8906_)return;
        try{
            if(!after){
                if(started)return;
                started=true;
                valid=player.f_36096_==menu && expected.equals(MenuActions.signature(menu));
            }else if(started){
                if(valid&&player.f_36096_==menu)result=expected.diff(MenuActions.signature(menu));
                closed=true;
            }
        }catch(RuntimeException|LinkageError e){
            // A failed observation must not break the player's packet handler.
            closed=true;
        }
    }
    Result result(){return result;}
    boolean finished(){return closed;}
    void close(){closed=true;}
}
