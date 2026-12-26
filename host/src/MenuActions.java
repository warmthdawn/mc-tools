package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import static dev.mcbench.Wire.*;

// Snapshot on the server. Re-check the exact same menu, slots, item tags and cursor
// on both sides before issuing one client inventory click. No retries of input.
final class MenuActions {
    private final GameSession s;
    private int revision;
    private ClientUI.Window window;
    private Signature seen;
    private AbstractContainerMenu serverMenu; // accessed only inside server tasks
    private BlockEntity observedOwner;
    private String observedOwnerRef;
    MenuActions(GameSession s) {this.s=s;}
    record Signature(List<String> items,String cursor) {
        boolean changed(int slot,Signature prediction) {
            return items.size()==prediction.items.size() && slot>=0 && slot<items.size()
                && (!items.get(slot).equals(prediction.items.get(slot)) || !cursor.equals(prediction.cursor));
        }
        boolean confirmed(int slot,Signature prediction,Signature actual) {
            if (!changed(slot,prediction) || items.size()!=actual.items.size()
                || !prediction.cursor.equals(actual.cursor)) return false;
            for (int i=0;i<items.size();i++) {
                if ((i==slot || !items.get(i).equals(prediction.items.get(i)))
                        && !prediction.items.get(i).equals(actual.items.get(i))) return false;
            }
            return true;
        }
    }
    private static String fingerprint(ItemStack v) {
        if (v.m_41619_()) return "";
        return v.m_41739_(new net.minecraft.nbt.CompoundTag()).toString();
    }
    static Signature signature(AbstractContainerMenu m) {
        if (m.f_38839_.size()>512) throw fail("too_many_slots");
        return new Signature(m.f_38839_.stream().map(slot->fingerprint(slot.m_7993_())).toList(),
            fingerprint(m.m_142621_()));
    }
    private static JsonElement stack(ItemStack v) {
        var item=CoreSurface.stack(v);
        return item.id()==null?JsonNull.INSTANCE:obj("item",item.id(),"count",item.count());
    }
    private String ref(int slot) {return "s"+window.ref().substring(1)+"."+revision+"."+slot;}
    private AbstractContainerMenu checked(ServerPlayer player) {
        var m=player.f_36096_;
        if (window==null || window.id()!=m.f_38840_ || m!=serverMenu) throw fail("stale_ref");
        if (observedOwnerRef!=null && (!observedOwnerRef.equals(s.views.existing(observedOwner))
            || s.views.pin(observedOwner.m_58899_()).be()!=observedOwner)) throw fail("stale_ref");
        return m;
    }
    private JsonObject sample(ServerPlayer p) {
        var m=checked(p);
        seen=signature(m); revision++;
        var slots=new JsonArray();
        BlockEntity direct=null;
        boolean multiple=false;
        for (var slot:m.f_38839_) {
            int i=slot.f_40219_;
            var v=CoreSurface.stack(slot.m_7993_());
            boolean furnace=m.getClass()==FurnaceMenu.class && i<3;
            String area=slot.f_40218_==p.m_150109_()?"player":furnace?"machine":"unknown";
            var row=obj("index",i,"ref",ref(i),"area",area,"item",v.id(),"count",v.count(),
                "backingIndex",slot.getSlotIndex(),"active",slot.m_6659_(),
                "menuX",slot.f_40220_,"menuY",slot.f_40221_);
            if (furnace) {
                row.addProperty("binding","confirmed");
                row.addProperty("role",List.of("input","fuel","output").get(i));
            }
            if (slot.f_40218_ instanceof BlockEntity be) {
                if (direct!=null && direct!=be) multiple=true;
                direct=be;
            }
            slots.add(row);
        }
        var owner=multiple || direct==null?null:s.views.existing(direct);
        if (observedOwnerRef!=null && (direct!=observedOwner || !observedOwnerRef.equals(owner))) throw fail("stale_ref");
        observedOwner=direct;
        observedOwnerRef=owner;
        return obj("source","game","side","server","ref",window.ref(),"owner",owner,
            "revision",revision,"cursor",stack(m.m_142621_()),"slots",slots);
    }
    JsonObject read() {
        var view=s.client(s.ui::window);
        return s.service(p->{
            observedOwner=null;
            observedOwnerRef=null;
            seen=null;
            window=view;
            serverMenu=p.f_36096_;
            return sample(p);
        });
    }
    JsonObject click(JsonObject a) {
        String wanted=str(a,"ref");
        if (seen==null || window==null) throw fail("stale_ref");
        int selected=-1;
        for (int i=0;i<seen.items().size();i++) if (wanted.equals(ref(i))) selected=i;
        if (selected<0) throw fail("stale_ref");
        int index=selected;
        String mode=a.has("mode")?str(a,"mode"):"left";
        if (!Set.of("left","right","shift").contains(mode)) throw fail("bad_button");
        s.service(p->{
            var m=checked(p);
            if (!seen.equals(signature(m))) throw fail("stale_ref");
            if (!m.f_38839_.get(index).m_6659_()) throw fail("disabled");
            return true;
        });
        var before=seen;
        // Invalidate all previous refs even on an unconfirmed click.
        seen=null;
        var predicted=s.client(()->{
            if (!window.equals(s.ui.window())) throw fail("stale_ref");
            var m=s.player.f_36096_;
            if (!before.equals(signature(m))) throw fail("menu_not_synced");
            if (!m.f_38839_.get(index).m_6659_()) throw fail("disabled");
            var type=mode.equals("shift")?ClickType.QUICK_MOVE:ClickType.PICKUP;
            s.sending();
            s.mc.f_91072_.m_171799_(window.id(),index,mode.equals("right")?1:0,type,s.player);
            return signature(m);
        });
        // The client's immediate prediction is not proof. A changed selected slot
        // or cursor, subsequently observed on the server, is required.
        if (!before.changed(index,predicted)) throw uncertain();
        long until=System.nanoTime()+2_000_000_000L;
        do {
            var confirmed=s.service(p->{
                var now=signature(checked(p));
                return before.confirmed(index,predicted,now) ? sample(p):null;
            });
            if (confirmed!=null) return confirmed;
            try {Thread.sleep(20);} catch (InterruptedException e) {Thread.currentThread().interrupt();throw uncertain();}
        } while (System.nanoTime()<until);
        throw uncertain();
    }
}
