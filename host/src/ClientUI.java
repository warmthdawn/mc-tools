package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraftforge.client.ForgeHooksClient;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.registries.ForgeRegistries;
import static dev.mcbench.Wire.*;

// All calls on the client thread. Screen coordinates are scaled GUI units.
final class ClientUI {
    private final GameSession session;
    private Screen previous;
    private long token=ThreadLocalRandom.current().nextInt(1000000,1000000000);
    private long revision;
    private List<AbstractWidget> controls=List.of();
    private String layout="";
    private String frame;
    private static final Map<String,Integer> KEYS=Map.of(
        "escape",256,"enter",257,"tab",258,"backspace",259,
        "right",262,"left",263,"down",264,"up",265);
    record Window(String ref,int id) {}
    ClientUI(GameSession s) {session=s;}
    private Screen track() {
        Screen s=session.mc.f_91080_;
        if (previous!=s) {
            previous=s; token++; revision++; controls=List.of(); layout="";
        }
        return s;
    }
    private String name(AbstractContainerMenu menu,Screen screen) {
        if (screen.getClass()==InventoryScreen.class) return "minecraft:inventory";
        if (menu!=null && menu.f_38840_!=0) {
            try {
                var type=ForgeRegistries.MENU_TYPES.getKey(menu.m_6772_());
                if (type!=null) return type.toString();
            } catch (UnsupportedOperationException ignored) {}
        }
        return screen.getClass().getName();
    }
    Window window() {
        if (!(track() instanceof AbstractContainerScreen<?> ui)) throw fail("no_menu");
        var menu=ui.m_6262_();
        if (menu!=session.player.f_36096_) throw fail("menu_changed");
        return new Window("m"+token+"."+menu.f_38840_,menu.f_38840_);
    }
    JsonElement read() {
        var s=track();
        if (s==null) return JsonNull.INSTANCE;
        AbstractContainerMenu menu=s instanceof AbstractContainerScreen<?> c ? c.m_6262_() : null;
        var next=new ArrayList<AbstractWidget>();
        var rows=new JsonArray();
        for (var child:s.m_6702_()) {
            if (!(child instanceof AbstractWidget w) || !w.f_93624_) continue;
            if (next.size()>=256) throw fail("too_many_widgets");
            next.add(w);
            var row=obj("x",w.m_252754_(),"y",w.m_252907_(),"width",w.m_5711_(),"height",w.m_93694_(),
                "kind",w instanceof EditBox?"text":w instanceof AbstractButton?"button":"widget",
                "label",w.m_6035_().getString(),"enabled",w.f_93623_,"focused",w.m_93696_());
            if (w instanceof EditBox box) row.addProperty("value",box.m_94155_());
            rows.add(row);
        }
        String now=s.f_96543_+"x"+s.f_96544_+":"+rows+(menu==null?"":MenuActions.signature(menu).toString());
        if (!now.equals(layout) || !next.equals(controls)) revision++;
        layout=now; controls=next; frame="f"+token+"."+revision;
        for (int i=0;i<next.size();i++) rows.get(i).getAsJsonObject().addProperty("ref","w"+token+"."+revision+"."+i);
        return obj("source","game","side","client","ref","g"+token,"frame",frame,
            "type",name(menu,s),"title",s.m_96636_().getString(),"owner",null,
            "menu",menu==null?null:window().ref(),"width",s.f_96543_,"height",s.f_96544_,"widgets",rows);
    }
    private JsonObject requireScreen() {
        var view=read();
        if (view.isJsonNull()) throw fail("no_screen");
        return view.getAsJsonObject();
    }
    JsonObject capture(JsonObject args) {
        var v=requireScreen();
        if (!frame.equals(str(args,"frame"))) throw fail("stale_frame");
        return picture(frame,v.get("width").getAsInt(),v.get("height").getAsInt());
    }
    JsonObject picture(String frame,int guiWidth,int guiHeight) {
        try (var image=Screenshot.m_92279_(session.mc.m_91385_())) {
            if ((long)image.m_84982_()*image.m_85084_()>16000000L) throw fail("image_too_large");
            var png=image.m_85121_();
            if (png.length>16000000) throw fail("image_too_large");
            return obj("side","client","frame",frame,"guiWidth",guiWidth,"guiHeight",guiHeight,
                "width",image.m_84982_(),"height",image.m_85084_(),"png",Base64.getEncoder().encodeToString(png));
        } catch (java.io.IOException e) {throw fail("capture_failed");}
    }
    private AbstractWidget widget(JsonObject view,String ref) {
        int i=0;
        for (var entry:view.getAsJsonArray("widgets")) {
            if (str(entry.getAsJsonObject(),"ref").equals(ref)) {
                var w=controls.get(i);
                if (!w.f_93623_) throw fail("disabled");
                return w;
            }
            i++;
        }
        throw fail("stale_ref");
    }
    private void bounds(Screen s,int x,int y) {
        if (x<0 || x>=s.f_96543_ || y<0 || y>=s.f_96544_) throw fail("out_of_bounds");
    }
    private void press(Screen s,int x,int y,int b) {
        if (ForgeHooksClient.onScreenMouseClickedPre(s,x,y,b) || track()!=s) return;
        boolean handled=s.m_6375_(x,y,b);
        boolean ok=ForgeHooksClient.onScreenMouseClickedPost(s,x,y,b,handled);
        if (!ok && track()==s) throw uncertain();
    }
    private void release(Screen s,int x,int y,int b) {
        if (track()!=s || ForgeHooksClient.onScreenMouseReleasedPre(s,x,y,b) || track()!=s) return;
        boolean handled=s.m_6348_(x,y,b);
        ForgeHooksClient.onScreenMouseReleasedPost(s,x,y,b,handled);
    }
    private void click(Screen s,int x,int y,int b) {
        bounds(s,x,y);
        if (!session.player.f_36096_.m_142621_().m_41619_()) throw fail("cursor_occupied");
        session.sending();
        try {press(s,x,y,b);} finally {release(s,x,y,b);}
    }
    private void drag(Screen s,JsonArray path,int b) {
        if (path==null || path.size()<2 || path.size()>32) throw fail("bad_path");
        int[] xs=new int[path.size()],ys=new int[path.size()];
        for (int i=0;i<path.size();i++) {
            if (!path.get(i).isJsonArray() || path.get(i).getAsJsonArray().size()!=2) throw fail("bad_path");
            var point=path.get(i).getAsJsonArray();
            xs[i]=num(point.get(0)); ys[i]=num(point.get(1));
            bounds(s,xs[i],ys[i]);
        }
        if (!session.player.f_36096_.m_142621_().m_41619_()) throw fail("cursor_occupied");
        session.sending();
        int last=0;
        try {
            press(s,xs[0],ys[0],b);
            for (int i=1;i<xs.length;i++) {
                if (track()!=s) throw uncertain();
                int x=xs[i],y=ys[i],dx=x-xs[i-1],dy=y-ys[i-1];
                last=i;
                if (ForgeHooksClient.onScreenMouseDragPre(s,x,y,b,dx,dy)) continue;
                if (track()!=s) throw uncertain();
                if (!s.m_7979_(x,y,b,dx,dy)) ForgeHooksClient.onScreenMouseDragPost(s,x,y,b,dx,dy);
            }
        } finally {release(s,xs[last],ys[last],b);}
    }
    private void key(Screen s,int k) {
        if (!ForgeHooksClient.onScreenKeyPressedPre(s,k,0,0) && track()==s && !s.m_7933_(k,0,0))
            ForgeHooksClient.onScreenKeyPressedPost(s,k,0,0);
        if (track()==s && !ForgeHooksClient.onScreenKeyReleasedPre(s,k,0,0) && track()==s && !s.m_7920_(k,0,0))
            ForgeHooksClient.onScreenKeyReleasedPost(s,k,0,0);
    }
    private int button(JsonObject a) {
        return switch(str(a,"button")) {case "left"->0;case "right"->1;default->throw fail("bad_button");};
    }
    JsonElement act(String op,JsonObject a) {
        var v=requireScreen();
        Screen s=previous;
        if (s.m_7043_() || session.mc.m_91265_()!=null) throw fail("overlay_or_pause");
        if (op.equals("screen.close") || op.equals("screen.key")) {
            if (!str(a,"ref").equals(str(v,"ref"))) throw fail("stale_ref");
            String key=op.equals("screen.close")?"escape":str(a,"key");
            if (!KEYS.containsKey(key)) throw fail("bad_key");
            if (key.equals("escape") && !session.player.f_36096_.m_142621_().m_41619_()) throw fail("cursor_occupied");
            session.sending();
            if (op.equals("screen.close")) s.m_7379_();
            else key(s,KEYS.get(key));
        } else if (op.equals("screen.drag")) {
            if (!frame.equals(str(a,"frame"))) throw fail("stale_frame");
            drag(s,a.getAsJsonArray("path"),button(a));
        } else if (op.equals("screen.clickAt") || op.equals("screen.scroll")) {
            if (!frame.equals(str(a,"frame"))) throw fail("stale_frame");
            int x=num(a.get("x")),y=num(a.get("y"));
            bounds(s,x,y);
            if (op.equals("screen.scroll")) {
                int n=num(a.get("amount"));
                if (n< -20 || n>20 || n==0) throw fail("bad_amount");
                session.sending();
                // Forge's convenience hook reads the OS cursor. Use our scaled coordinates.
                if (!MinecraftForge.EVENT_BUS.post(new ScreenEvent.MouseScrolled.Pre(s,x,y,n))
                    && track()==s && !s.m_6050_(x,y,n))
                    MinecraftForge.EVENT_BUS.post(new ScreenEvent.MouseScrolled.Post(s,x,y,n));
            } else click(s,x,y,button(a));
        } else {
            var w=widget(v,str(a,"ref"));
            if (op.equals("screen.type")) {
                String text=str(a,"text");
                if (!(w instanceof EditBox) || !w.m_93696_()) throw fail("not_focused");
                if (text.isEmpty() || text.length()>128 || text.chars().anyMatch(c->Character.isISOControl(c)||Character.isSurrogate((char)c)))
                    throw fail("bad_text");
                session.sending();
                for (char ch:text.toCharArray()) {
                    if (track()!=s || !w.m_93696_()) throw uncertain();
                    if (ForgeHooksClient.onScreenCharTypedPre(s,ch,0)) continue;
                    if (track()!=s || !w.m_93696_()) throw uncertain();
                    if (!s.m_5534_(ch,0)) {
                        ForgeHooksClient.onScreenCharTypedPost(s,ch,0);
                        throw uncertain();
                    }
                }
            } else {
                int x=w.m_252754_()+w.m_5711_()/2, y=w.m_252907_()+w.m_93694_()/2;
                if (s.m_94729_(x,y).orElse(null)!=w) throw fail("occluded");
                click(s,x,y,0);
            }
        }
        revision++;
        return read();
    }
}
