package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import static dev.mcbench.Wire.*;

// An overlay callback can run without drawing anything. Only report collected
// text as such. A Color event is a later draw stage, never proof of visible pixels.
final class HudTrace {
    private final JsonArray overlays=new JsonArray();
    private String active;
    private JsonArray tips;
    private JsonObject latest;
    private boolean truncated;
    private int budget=8192;
    void begin(String id) {
        active=id; latest=null;
        if (overlays.size()>=128 || id.length()>256) {truncated=true;active=null;}
        tips=active==null?null:new JsonArray();
    }
    boolean accepting() {return active!=null && budget>0 && tips.size()<8;}
    void tooltip(List<String> lines,int nonText,boolean limited) {
        latest=null;
        if (!accepting()) {if (active!=null) truncated=true;return;}
        var text=new JsonArray();
        for (var line:lines) {
            if (text.size()>=32 || budget==0) {limited=true;break;}
            int n=Math.min(Math.min(256,line.length()),budget);
            if (n<line.length()) {
                limited=true;
                if (n>0 && Character.isHighSurrogate(line.charAt(n-1))) n--;
            }
            budget-=n;
            text.add(line.substring(0,n));
        }
        latest=obj("lines",text,"nonText",nonText,"stage","gathered","truncated",limited);
        tips.add(latest);
    }
    void color(int x,int y) {
        if (latest==null) return;
        latest.addProperty("stage","color");
        latest.add("anchor",JSON.toJsonTree(new int[]{x,y}));
        latest=null;
    }
    void close(String id) {
        if (active!=null && active.equals(id)) overlays.add(obj("id",id,"tooltips",tips));
        active=null; tips=null; latest=null;
    }
    void partial() {truncated=true;}
    JsonObject result() {return obj("overlays",overlays,"truncated",truncated);}
}
