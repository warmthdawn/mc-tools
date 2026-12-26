package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Stream;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.crafting.RecipeManager;
import static dev.mcbench.Wire.*;

// One direct query on the server thread. No class loading by name, recipe matching,
// generation of result stacks or persistent index across data pack reloads.
final class RuntimeSearch {
    private static final int MAX_SCAN=131072;
    private final String kind, text;
    private final boolean mixins;
    private final ResourceLocation id;
    private final int skip, limit;
    private final JsonArray rows=new JsonArray();
    private final JsonObject out;
    private int scanned, matches;
    private boolean partial, more;

    static JsonObject find(RegistryAccess access, RecipeManager recipes, JsonObject a) {
        var search=new RuntimeSearch(a);
        if(search.kind.equals("recipe")&&RecipeSearch.filtered(a))return RecipeSearch.find(access,recipes,a);
        return search.lookup(access,recipes,a);
    }

    private static ResourceLocation key(JsonObject a,String name) {
        String input=str(a,name);
        if (input.length()>256 || !input.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) throw fail("bad_"+name);
        var id=ResourceLocation.m_135820_(input);
        if (id==null) throw fail("bad_"+name);
        return id;
    }

    private RuntimeSearch(JsonObject a) {
        kind=str(a,"kind");
        boolean scoped=kind.equals("entry") || kind.equals("tag");
        if (!scoped && !kind.equals("recipe") && !kind.equals("registry")) throw fail("bad_kind");
        var keys=new HashSet<>(List.of("kind","id","text","offset","limit"));
        if (kind.equals("entry") || kind.equals("recipe")) keys.add("mixins");
        mixins=GameQueries.flag(a,"mixins");
        if (kind.equals("recipe"))keys.addAll(RecipeSearch.FILTERS);
        if (scoped) keys.add("registry");
        if (kind.equals("entry")) keys.add("tag");
        if (kind.equals("tag")) keys.add("entry");
        if (!keys.containsAll(a.keySet()) || a.has("id") && a.has("text")) throw fail("bad_filter");
        text=a.has("text")?str(a,"text"):"";
        id=a.has("id")?key(a,"id"):null;
        skip=a.has("offset")?num(a.get("offset")):0;
        limit=a.has("limit")?num(a.get("limit")):16;
        if (text.length()>128 || skip<0 || skip>=MAX_SCAN || limit<1 || limit>128) throw fail("bad_filter");
        out=obj("kind",kind);
    }

    private JsonObject lookup(RegistryAccess access,RecipeManager recipes,JsonObject a) {
        switch(kind) {
            case "registry" -> collect(access.m_206193_().map(e->e.f_206233_().m_135782_()),null);
            case "recipe" -> {
                if (id!=null) one(id,recipes.m_44043_(id).orElse(null));
                else collect(recipes.m_44073_(),k->recipes.m_44043_(k).orElse(null));
            }
            default -> {
                var name=key(a,"registry");
                out.addProperty("registry",name.toString());
                var registry=access.m_6632_(ResourceKey.m_135788_(name))
                    .orElseThrow(()->fail("unknown_registry"));
                registry(registry,a);
            }
        }
        out.add("rows",rows);
        out.addProperty("scanned",scanned);
        out.addProperty("partial",partial);
        out.add("nextOffset",more?new JsonPrimitive(skip+rows.size()):JsonNull.INSTANCE);
        return out;
    }

    private <T> void registry(Registry<T> registry,JsonObject a) {
        if (a.has("entry")) {
            var entry=key(a,"entry");
            out.addProperty("entry",entry.toString());
            var holder=registry.m_203636_(ResourceKey.m_135785_(registry.m_123023_(),entry))
                .orElseThrow(()->fail("unknown_entry"));
            collect(holder.m_203616_().map(TagKey::f_203868_),null);
            if(id!=null&&skip==0){
                // Named.contains() can delegate to the holder itself. Compare the actual listed values.
                var key=TagKey.m_203882_(registry.m_123023_(),id);
                var list=registry.m_203431_(key);
                if(list.isPresent()&&list.get().m_203632_()>MAX_SCAN)partial=true;
                else{
                    boolean listed=list.isPresent()&&list.get().m_203614_().anyMatch(holder::equals);
                    compare(entry,id,listed,holder.m_203656_(key));
                }
            }
        } else if (kind.equals("tag")) {
            collect(registry.m_203613_().map(TagKey::f_203868_),null);
        } else if (a.has("tag")) {
            var tag=key(a,"tag");
            out.addProperty("tag",tag.toString());
            var filter=TagKey.m_203882_(registry.m_123023_(),tag);
            var members=registry.m_203431_(filter).orElseThrow(()->fail("unknown_tag"));
            collect(members.m_203614_().map(h->h.m_203543_().orElseThrow(()->fail("unkeyed_holder")).m_135782_()),
                registry::m_7745_);
            // Inspect only this page, plus a specifically requested entry when absent.
            for(var row:rows){
                var entry=ResourceLocation.m_135820_(str(row.getAsJsonObject(),"id"));
                var holder=registry.m_203636_(ResourceKey.m_135785_(registry.m_123023_(),entry));
                compare(entry,tag,true,holder.isPresent()&&holder.get().m_203656_(filter));
            }
            if(id!=null&&rows.isEmpty()&&skip==0&&!partial){
                var holder=registry.m_203636_(ResourceKey.m_135785_(registry.m_123023_(),id));
                if(holder.isPresent())compare(id,tag,false,holder.get().m_203656_(filter));
            }
        } else if (id!=null) {
            // Defaulted registries can return air for a missing key.
            one(id,registry.m_7804_(id)?registry.m_7745_(id):null);
        } else {
            collect(registry.m_6566_().stream(),registry::m_7745_);
        }
    }

    private void compare(ResourceLocation entry,ResourceLocation tag,boolean listed,boolean bound) {
        if(listed==bound)return;
        partial=true;
        if(!out.has("conflicts"))out.add("conflicts",new JsonArray());
        out.getAsJsonArray("conflicts").add(obj("entry",entry.toString(),"tag",tag.toString(),
            "listed",listed,"bound",bound));
    }

    private void one(ResourceLocation key,Object value) {
        scanned=1;
        if (value!=null && skip==0) rows.add(row(key,value));
    }

    private JsonObject row(ResourceLocation key,Object value) {
        var r=obj("id",key.toString());
        if (value!=null) {
            r.addProperty("implementation",value.getClass().getName());
            if(mixins)GameQueries.mixins(value.getClass(),r);
        }
        return r;
    }

    private void collect(Stream<ResourceLocation> keys,Function<ResourceLocation,?> value) {
        try (keys) {
            var it=keys.iterator();
            while(it.hasNext()) {
                if (scanned>=MAX_SCAN) {partial=true;break;}
                var key=it.next(); ++scanned;
                if (id!=null && !id.equals(key)) continue;
                if (!text.isEmpty() && !key.toString().contains(text)) continue;
                if (matches++<skip) continue;
                if (rows.size()==limit) {more=true;break;}
                rows.add(row(key,value==null?null:value.apply(key)));
            }
        }
    }
}
