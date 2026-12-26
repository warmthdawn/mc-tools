package dev.mcbench;

import com.google.gson.JsonObject;
import java.util.*;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraftforge.client.settings.KeyConflictContext;
import static dev.mcbench.Wire.*;

// Client thread, on explicit request only. The JS SDK ranks this short-lived
// local index and exposes a bounded page, never a tool for every key binding.
final class ActionViews {
    record Row(String id,String label,String category,String categoryLabel,String key,
               String modifier,String context,Boolean active) {}
    private static String label(String name) {
        String value=I18n.m_118938_(name);
        return value.equals(name)?null:value;
    }
    private static Row read(KeyMapping m) {
        String id=m.m_90860_(),category=m.m_90858_();
        var context=m.getKeyConflictContext();
        String kind=context instanceof KeyConflictContext known?known.name():context.getClass().getName();
        Boolean active;
        try { active=context.isActive(); }
        catch(RuntimeException | LinkageError uncertain) { active=null; }
        // Never poll consumeClick() here. It would steal an input from the mod.
        return new Row(id,label(id),category,label(category),m.getKey().m_84874_(),
            m.getKeyModifier().name(),kind,active);
    }
    static JsonObject index(Minecraft mc, JsonObject args) {
        if (args.size()!=0) throw fail("bad_filter");
        var keys=mc.f_91066_.f_92059_;
        if(keys.length>8192)throw fail("too_many_mappings");
        var screen=mc.f_91080_;
        var focus=screen==null?null:screen.m_7222_();
        var rows=new ArrayList<Row>();
        int warnings=0;
        for(var m:keys) {
            try {
                var row=read(m);
                if(row.active()==null)warnings++;
                rows.add(row);
            } catch(RuntimeException | LinkageError brokenMapping) { warnings++; }
        }
        return obj("source","forge","side","client","rows",rows,"warnings",warnings,
            "view",obj("screen",screen==null?null:screen.getClass().getName(),
                "focus",focus==null?null:focus.getClass().getName(),"overlay",mc.m_91265_()!=null));
    }
}
