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
import net.minecraftforge.registries.ForgeRegistries;
import static dev.mcbench.Wire.*;

// All calls on the client thread. Screen coordinates are scaled GUI units.
final class ClientUI {
    static final List<String> SCREENS=List.of("screen.read","screen.capture","screen.click","screen.clickAt",
        "screen.drag","screen.scroll","screen.type","screen.key","screen.close");
    private final net.minecraft.client.Minecraft mc;
    private final GameSession session;
    private boolean sent;

    ClientUI(net.minecraft.client.Minecraft client){mc=client;session=null;}
    private boolean occupied(){
        return session!=null&&!session.player.f_36096_.m_142621_().m_41619_();
    }
    private void send(){
        if(session!=null)session.sending();
        else if(!beforeWorld())throw fail("world_changed");
        sent=true;
    }
    boolean beforeWorld(){
        if(!VirtualInput.enabled() || mc.m_91400_() || mc.m_91092_()!=null || mc.f_91074_!=null
            || mc.f_91073_!=null || mc.m_91403_()!=null)return false;
        var s=mc.f_91080_;
        return s instanceof net.minecraft.client.gui.screens.TitleScreen
            || s instanceof net.minecraft.client.gui.screens.ConfirmScreen
            || s!=null && s.getClass().getPackageName().equals("net.minecraft.client.gui.screens.worldselection");
    }
    JsonElement startScreen(String op,JsonObject args){
        if(!SCREENS.contains(op)||!beforeWorld())throw fail("no_local_world");
        sent=false;
        try{
            return switch(op){
                case "screen.read" -> read(args);
                case "screen.capture" -> capture(args);
                default -> act(op,args);
            };
        }catch(RuntimeException e){if(sent)throw uncertain();throw e;}
    }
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
    ClientUI(GameSession s) {session=s;mc=s.mc;}
    private Screen track() {
        Screen s=mc.f_91080_;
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
        if (session==null || menu!=session.player.f_36096_) throw fail("menu_changed");
        return new Window("m"+token+"."+menu.f_38840_,menu.f_38840_);
    }
    void coordinates(Window expected,JsonArray rows) {
        if (!expected.equals(window())) throw fail("stale_ref");
        var screen=(AbstractContainerScreen<?>)previous;
        var slots=screen.m_6262_().f_38839_;
        if (rows.size()!=slots.size()) throw fail("menu_not_synced");
        for(int i=0;i<slots.size();i++){
            var slot=slots.get(i);
            var row=rows.get(i).getAsJsonObject();
            int x=slot.f_40220_,y=slot.f_40221_;
            row.addProperty("menuX",x);row.addProperty("menuY",y);
            if(slot.m_6659_()&&x>=-screen.getGuiLeft()&&y>=-screen.getGuiTop()
                &&x<screen.f_96543_-screen.getGuiLeft()&&y<screen.f_96544_-screen.getGuiTop()){
                row.addProperty("guiX",x+screen.getGuiLeft());row.addProperty("guiY",y+screen.getGuiTop());
            }
        }
    }
    JsonElement read(){return read(new JsonObject());}
    JsonElement read(JsonObject args){return ScreenReaders.page(snapshot(),args);}
    private JsonElement snapshot() {
        var s=track();
        if (s==null || session==null && !beforeWorld()) return JsonNull.INSTANCE;
        AbstractContainerMenu menu=s instanceof AbstractContainerScreen<?> c ? c.m_6262_() : null;
        var next=new ArrayList<AbstractWidget>();
        var rows=new JsonArray();
        for (var child:s.m_6702_()) {
            if (!(child instanceof AbstractWidget w) || !w.f_93624_
                || !ScreenReaders.inside(s,w.m_252754_(),w.m_252907_(),w.m_5711_(),w.m_93694_())) continue;
            if (next.size()>=256) throw fail("too_many_widgets");
            next.add(w);
            var row=obj("x",w.m_252754_(),"y",w.m_252907_(),"width",w.m_5711_(),"height",w.m_93694_(),
                "kind",w instanceof EditBox?"text":w instanceof AbstractButton?"button":"widget",
                "label",w.m_6035_().getString(),"enabled",w.f_93623_,"focused",w.m_93696_());
            if (w instanceof EditBox box) row.addProperty("value",box.m_94155_());
            rows.add(row);
        }
        var extensions=ScreenReaders.append(s,rows);
        String now=s.f_96543_+"x"+s.f_96544_+":"+rows+extensions+(menu==null?"":MenuActions.signature(menu).toString());
        if (!now.equals(layout) || !next.equals(controls)) revision++;
        layout=now; controls=next; frame="f"+token+"."+revision;
        for (int i=0;i<rows.size();i++) rows.get(i).getAsJsonObject().addProperty("ref",
            (i<next.size()?"w":"u")+token+"."+revision+"."+i);
        return obj("source","game","side","client","ref","g"+token,"frame",frame,
            "type",name(menu,s),"title",s.m_96636_().getString(),"owner",null,
            "extensions",extensions,"widgetSource",extensions.size()>0?"extended":rows.size()==0?"none":"vanilla",
            "menu",menu==null?null:window().ref(),"width",s.f_96543_,"height",s.f_96544_,"widgets",rows);
    }
    private JsonObject requireScreen() {
        var view=snapshot();
        if (view.isJsonNull()) throw fail("no_screen");
        return view.getAsJsonObject();
    }
    JsonObject capture(JsonObject args) {
        var v=requireScreen();
        if (!frame.equals(str(args,"frame"))) throw fail("stale_frame");
        if(args.has("sinceFrame")&&frame.equals(str(args,"sinceFrame")))
            return obj("side","client","frame",frame,"skipped","same_frame");
        return picture(frame,v.get("width").getAsInt(),v.get("height").getAsInt(),since(args));
    }
    static String since(JsonObject args){
        if(!args.has("since"))return null;
        String id=str(args,"since");
        if(!id.matches("[0-9a-f]{64}"))throw fail("bad_since");
        return id;
    }
    JsonObject picture(String frame,int guiWidth,int guiHeight,String since) {
        try (var image=Screenshot.m_92279_(mc.m_91385_())) {
            if ((long)image.m_84982_()*image.m_85084_()>16000000L) throw fail("image_too_large");
            var png=image.m_85121_();
            if (png.length>16000000) throw fail("image_too_large");
            String id=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(png));
            var info=obj("side","client","frame",frame,"guiWidth",guiWidth,"guiHeight",guiHeight,
                "width",image.m_84982_(),"height",image.m_85084_(),"imageId",id,"unchanged",id.equals(since));
            if(!id.equals(since))info.addProperty("png",Base64.getEncoder().encodeToString(png));
            return info;
        } catch(java.security.NoSuchAlgorithmException e){throw fail("digest_unavailable");}
        catch (java.io.IOException e) {throw fail("capture_failed");}
    }
    private AbstractWidget widget(JsonObject view,String ref) {
        int i=0;
        for (var entry:view.getAsJsonArray("widgets")) {
            if (str(entry.getAsJsonObject(),"ref").equals(ref)) {
                if(i>=controls.size())throw fail("not_editable");
                var w=controls.get(i);
                if (!w.f_93623_) throw fail("disabled");
                return w;
            }
            i++;
        }
        throw fail("stale_ref");
    }
    private JsonObject node(JsonObject view,String ref){
        for(var el:view.getAsJsonArray("widgets")){
            var row=el.getAsJsonObject();
            if(!ref.equals(str(row,"ref")))continue;
            if(!row.has("source")||!row.get("enabled").getAsBoolean())throw fail("disabled");
            return row;
        }
        throw fail("stale_ref");
    }
    // Called on the I/O worker. FTB-style UIs compute hover during rendering,
    // so use the real input path and re-check the target after pointer movement.
    JsonElement clickNode(String ref){
        var args=session.client(()->{
            var view=requireScreen();
            var row=node(view,ref);
            int x=num(row.get("x"))+num(row.get("width"))/2,y=num(row.get("y"))+num(row.get("height"))/2;
            // Some mod UIs route mouse events by the last rendered hover.
            // A synthetic click at x/y alone can activate a different widget.
            if(!VirtualInput.enabled())throw fail("virtual_input_required");
            return obj("frame",frame,"sequence",List.of(obj("type","move","x",x,"y",y),
                obj("type","wait","ticks",2),obj("type","tap","button","left")));
        });
        VirtualInput.request(session,"input.sequence",args,()->node(requireScreen(),ref));
        return session.client(()->{revision++;return read();});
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
        if (occupied()) throw fail("cursor_occupied");
        send();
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
        if (occupied()) throw fail("cursor_occupied");
        send();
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
        if ((session!=null && s.m_7043_() && !VirtualInput.enabled()) || mc.m_91265_()!=null) throw fail("overlay_or_pause");
        if (op.equals("screen.close") || op.equals("screen.key")) {
            if (!str(a,"ref").equals(str(v,"ref"))) throw fail("stale_ref");
            String key=op.equals("screen.close")?"escape":str(a,"key");
            if (!KEYS.containsKey(key)) throw fail("bad_key");
            if (key.equals("escape") && occupied()) throw fail("cursor_occupied");
            send();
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
                send();
                PlatformClient.scroll(s,x,y,n,this::track);
            } else click(s,x,y,button(a));
        } else {
            var w=widget(v,str(a,"ref"));
            if (op.equals("screen.type")) {
                String text=str(a,"text");
                if (!(w instanceof EditBox) || !w.m_93696_()) throw fail("not_focused");
                if (text.isEmpty() || text.length()>128 || text.chars().anyMatch(c->Character.isISOControl(c)||Character.isSurrogate((char)c)))
                    throw fail("bad_text");
                send();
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
