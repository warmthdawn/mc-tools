package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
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
    private Signature seen,clientSeen;
    private AbstractContainerMenu serverMenu; // accessed only inside server tasks
    private BlockEntity observedOwner;
    private String observedOwnerRef;
    MenuActions(GameSession s) {this.s=s;}
    record Item(CoreSurface.Stack stack,String data,CompoundTag shared) {
        // Server fields must be present and equal. A client tooltip may cache
        // additional fields. Preserve list order and exact scalar values.
        boolean sameVisible(Item client){
            return stack.equals(client.stack)&&(shared==null?client.shared==null:
                NbtUtils.m_129235_(shared,client.shared,false));
        }
    }
    record Signature(List<Item> items,Item cursor) {
        // Server-only capabilities and lazy client tags may legitimately differ.
        // Never compare a client serialization of the entire inventory to a server
        // serialization. Pin each side independently and check the shared contents.
        boolean aligned(Signature client) {
            if (items.size()!=client.items.size() || !cursor.sameVisible(client.cursor)) return false;
            for (int i=0;i<items.size();i++)
                if (!items.get(i).stack.equals(client.items.get(i).stack)) return false;
            return true;
        }
        MenuReceipt.Result diff(Signature other) {
            if (items.size()!=other.items.size()) return null;
            var changed=new ArrayList<Integer>();
            for(int i=0;i<items.size();i++)if(!items.get(i).equals(other.items.get(i)))changed.add(i);
            return new MenuReceipt.Result(List.copyOf(changed),!cursor.equals(other.cursor));
        }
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
    private static Item fingerprint(ItemStack v) {
        var item=CoreSurface.stack(v);
        if(item.id()==null)return new Item(item,"",null);
        var share=PlatformClient.shared(v);
        return new Item(item,PlatformClient.identity(v,share),
            share==null||share.m_128456_()?null:share.m_6426_());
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
                "backingIndex",slot.getSlotIndex(),"active",slot.m_6659_());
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
    private static void waitForSync(){
        try {Thread.sleep(15);} catch (InterruptedException e) {Thread.currentThread().interrupt();throw fail("interrupted");}
    }
    private JsonObject present(JsonObject result){
        clientSeen=null;
        long until=System.nanoTime()+300_000_000L;
        do {
            var rows=result.getAsJsonArray("slots");
            var current=s.client(()->{
                s.ui.coordinates(window,rows);
                return signature(s.player.f_36096_);
            });
            if(seen.aligned(current)){clientSeen=current;break;}
            if(System.nanoTime()>=until)break;
            waitForSync();
            result=s.service(this::sample);
        }while(true);
        result.addProperty("synced",clientSeen!=null);
        return result;
    }
    private JsonObject afterClick(JsonObject confirmation){
        // Crafting grids can coalesce updates across multiple broadcasts.
        // Allow a short settling window on the I/O worker only. Delayed changes
        // outside that window still invalidate the revision before the next click.
        int ready=s.service(p->s.server.m_129921_()+(checked(p).f_38839_.stream()
            .anyMatch(slot->slot instanceof ResultSlot||slot.f_40218_ instanceof ResultContainer)?3:1));
        long until=System.nanoTime()+400_000_000L;
        do{
            waitForSync();
        }while(s.service(p->s.server.m_129921_())-ready<0&&System.nanoTime()<until);
        var result=present(s.service(this::sample));
        result.add("confirmation",confirmation);
        return result;
    }
    JsonObject read() {
        var view=s.client(s.ui::window);
        return present(s.service(p->{
            observedOwner=null;
            observedOwnerRef=null;
            seen=null;
            window=view;
            serverMenu=p.f_36096_;
            return sample(p);
        }));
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
        int button=mode.equals("right")?1:0;
        var type=mode.equals("shift")?ClickType.QUICK_MOVE:ClickType.PICKUP;
        if(clientSeen==null)throw fail("menu_not_synced");
        var before=seen;
        var receipt=s.service(p->{
            var m=checked(p);
            if (!before.equals(signature(m))) throw fail("stale_ref");
            if (!m.f_38839_.get(index).m_6659_()) throw fail("disabled");
            return new MenuReceipt(p,before,index,button,type);
        });
        // Invalidate all previous refs even on an unconfirmed click.
        seen=null;
        try{
            var predicted=s.client(()->{
                if (!window.equals(s.ui.window())) throw fail("stale_ref");
                var m=s.player.f_36096_;
                var current=signature(m);
                if (!clientSeen.equals(current)||!before.items.get(index).sameVisible(current.items.get(index)))
                    throw fail("menu_not_synced");
                if (!m.f_38839_.get(index).m_6659_()) throw fail("disabled");
                s.sending();
                receipt.send(()->s.mc.f_91072_.m_171799_(window.id(),index,button,type,s.player));
                return signature(m);
            });
            // A filled result slot can immediately refill, and modded workbenches
            // often predict nothing. Prefer changes during *this* packet handler.
            long until=System.nanoTime()+2_000_000_000L;
            do {
                var confirmed=s.service(p->{
                    var m=checked(p);
                    var proof=receipt.result();
                    String source="server.packet";
                    if (proof==null){
                        if(receipt.finished())throw uncertain();
                        // If another mod replaced the packet, require an exact
                        // server match to a changed client prediction.
                        if(!before.equals(clientSeen)||!before.confirmed(index,predicted,signature(m)))return null;
                        source="server.prediction_match";
                        proof=before.diff(predicted);
                    }
                    if(proof==null||!proof.cursorChanged()&&proof.changed().isEmpty())throw uncertain();
                    return obj("source",source,"slot",index,"mode",mode,
                        "changedSlots",proof.changed(),"cursorChanged",proof.cursorChanged());
                });
                if (confirmed!=null) return afterClick(confirmed);
                waitForSync();
            } while (System.nanoTime()<until);
            throw uncertain();
        } finally{receipt.close();}
    }
}
