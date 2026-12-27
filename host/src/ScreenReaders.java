package dev.mcbench;

import java.util.*;
import java.util.function.BiConsumer;
import com.google.gson.*;
import net.minecraft.client.gui.screens.Screen;
import static dev.mcbench.Wire.*;

// Client-only, read-only SPI. Controls use scaled screen coordinates. A reader
// describes a click target, never supplies a callback that mutates the game.
public final class ScreenReaders {
    public static final int API=1;
    private static final Map<String,BiConsumer<Screen,View>> readers=new TreeMap<>();
    private ScreenReaders(){}
    public static synchronized boolean register(int version,String id,BiConsumer<Screen,View> reader){
        return HudReaders.valid(version,id)&&reader!=null&&readers.size()<16&&readers.putIfAbsent(id,reader)==null;
    }
    static synchronized boolean builtin(String id){return readers.containsKey(id);}
    private static synchronized Map<String,BiConsumer<Screen,View>> snapshot(){
        var all=new TreeMap<>(readers);
        ProjectPlugins.active.screens.forEach((id,fn)->all.put(id,fn::accept));
        return all;
    }
    static List<String> names(){return List.copyOf(snapshot().keySet());}

    public static final class View {
        private final Screen screen;
        private final String source;
        private final List<JsonObject> rows=new ArrayList<>();
        private JsonObject info;
        private boolean truncated;
        private int budget=65536;
        private View(Screen screen,String source){this.screen=screen;this.source=source;}
        public void describe(JsonObject value){
            info=BlockReaders.bounded(value).getAsJsonObject("data");
        }
        public void truncate(){truncated=true;}
        public void add(String kind,String label,int x,int y,int width,int height,boolean clickable,JsonObject data){
            if(!inside(screen,x,y,width,height))return;
            if(rows.size()>=256||budget<=0){truncate();return;}
            if(kind==null||!kind.matches("[a-z][a-z0-9_]{0,47}"))throw new IllegalArgumentException();
            if(label==null)label="";
            if(label.length()>200){label=label.substring(0,200);truncate();}
            var row=obj("source",source,"kind",kind,"label",label,"x",x,"y",y,
                "width",width,"height",height,"enabled",clickable);
            if(data!=null&&data.size()>0)row.add("data",BlockReaders.bounded(data).get("data"));
            budget-=row.toString().length();
            if(budget>=0)rows.add(row);else truncate();
        }
    }
    static void apply(Object target,JsonObject data){
        View view=(View)target;
        if(data.has("data"))view.describe(data.getAsJsonObject("data"));
        if(GameQueries.flag(data,"partial"))view.truncate();
        if(data.has("widgets"))for(var el:data.getAsJsonArray("widgets")){
            var item=el.getAsJsonObject();
            view.add(str(item,"kind"),str(item,"label"),num(item.get("x")),num(item.get("y")),
                num(item.get("width")),num(item.get("height")),GameQueries.flag(item,"enabled"),item.getAsJsonObject("data"));
        }
    }
    static boolean inside(Screen s,int x,int y,int w,int h){
        return w>0 && h>0 && x>=0 && y>=0 && (long)x+w<=s.f_96543_ && (long)y+h<=s.f_96544_;
    }
    static JsonObject append(Screen screen,JsonArray rows){
        var active=new JsonObject();
        snapshot().forEach((name,reader)->{
            var view=new View(screen,name);
            try{reader.accept(screen,view);}
            catch(RuntimeException|LinkageError e){
                active.add(name,obj("status","reader_error","type",e.getClass().getSimpleName()));return;
            }
            if(view.info==null&&view.rows.isEmpty()&&!view.truncated)return;
            for(var row:view.rows){
                if(rows.size()>=256){view.truncate();break;}
                rows.add(row);
            }
            var entry=obj("status",view.truncated?"partial":"ok");
            if(view.info!=null)entry.add("data",view.info);
            active.add(name,entry);
        });
        return active;
    }

    // References refer to the full snapshot. Filtering/page size never changes
    // the underlying geometry and never renumbers a target.
    static JsonElement page(JsonElement screen,JsonObject args){
        if(screen.isJsonNull())return screen;
        var view=screen.getAsJsonObject();
        int limit=args.has("limit")?num(args.get("limit")):32,offset=args.has("offset")?num(args.get("offset")):0;
        if(limit<1||limit>256||offset<0)throw fail("bad_page");
        String text=args.has("text")?str(args,"text").toLowerCase(Locale.ROOT):"";
        String kind=args.has("kind")?str(args,"kind"):null;
        var all=view.getAsJsonArray("widgets");
        var rows=new JsonArray();
        int matched=0;
        for(var el:all){
            var row=el.getAsJsonObject();
            if(kind!=null&&!str(row,"kind").equals(kind))continue;
            if(!text.isEmpty()&&!str(row,"label").toLowerCase(Locale.ROOT).contains(text)
                &&!(row.has("data")&&row.get("data").toString().toLowerCase(Locale.ROOT).contains(text)))continue;
            if(matched++>=offset&&rows.size()<limit)rows.add(row);
        }
        view.add("widgets",rows);
        view.add("page",obj("total",all.size(),"matched",matched,"offset",offset,"more",matched-offset>rows.size()));
        return view;
    }
}
