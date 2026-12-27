package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.material.Fluid;
import static dev.mcbench.Wire.*;

// Trusted, optional client adapters. No JEI or EMI symbols on the core classpath.
// A lookup belongs to one request, including both sides of an intersection.
public final class RecipeViewers {
    private RecipeViewers() {}
    public record Ingredient(ItemStack item, Fluid fluid) {}
    // Only resolve IDs for returned rows. In particular, an EMI compatibility
    // wrapper may have a synthetic display ID and a different backing recipe.
    public record Hit(String category, Object recipe, boolean direct, Supplier<ResourceLocation> displayId,
                      Supplier<?> backing) {
        private JsonObject row() {
            var result=obj("category",category,"id",Objects.toString(displayId.get(),null),"implementation",recipe.getClass().getName());
            ResourceLocation backingId=null;
            try {
                var value=backing.get();
                if (value!=null) backingId=Platform.backingId(value);
            } catch (RuntimeException | LinkageError e) {
                result.addProperty("backingError",true);
            }
            result.addProperty("backingId",Objects.toString(backingId,null));
            return result;
        }
    }
    public interface Lookup {
        Stream<Hit> find(Ingredient key, boolean input, String category, boolean includeHidden);
    }
    private record Reader(Supplier<Lookup> open,boolean hidden){}
    private static final Map<String,Reader> readers=new TreeMap<>();
    private static final int MAX=4096;
    public static synchronized boolean register(String name,Supplier<Lookup> open,boolean supportsHidden) {
        return name.matches("[a-z][a-z0-9_]{0,47}")&&open!=null&&
            readers.putIfAbsent(name,new Reader(open,supportsHidden))==null;
    }
    static synchronized List<String> names() { return List.copyOf(readers.keySet()); }

    private static ResourceLocation key(JsonObject args,String name) {
        var value=str(args,name);
        if (value.length()>256 || !value.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) throw fail("bad_"+name);
        var id=ResourceLocation.m_135820_(value);
        if (id==null) throw fail("bad_"+name);
        return id;
    }
    private static Ingredient ingredient(RegistryAccess access,JsonObject a,String field) {
        if (!a.has(field)) return null;
        if (a.get(field).isJsonObject()) {
            var value=a.getAsJsonObject(field);
            if (!value.keySet().equals(Set.of("fluid"))) throw fail("bad_"+field);
            var id=key(value,"fluid");
            var fluids=access.m_175515_(Registries.f_256808_);
            if (!fluids.m_7804_(id) || id.toString().equals("minecraft:empty")) throw fail("unknown_fluid");
            return new Ingredient(null,fluids.m_7745_(id));
        }
        var id=key(a,field);
        var items=access.m_175515_(Registries.f_256913_);
        if (!items.m_7804_(id)) throw fail("unknown_item");
        var stack=new ItemStack(items.m_7745_(id));
        if (stack.m_41619_()) throw fail("empty_item");
        return new Ingredient(stack,null);
    }

    static JsonObject find(RegistryAccess access,JsonObject a) {
        if (!Set.of("viewer","input","output","category","includeHidden","limit","offset").containsAll(a.keySet())
            || (!a.has("input") && !a.has("output"))) throw fail("bad_filter");
        String viewer=str(a,"viewer");
        Reader reader;
        synchronized (RecipeViewers.class) {reader=readers.get(viewer);}
        if (reader==null) throw fail("viewer_unavailable");
        int limit=a.has("limit")?num(a.get("limit")):16;
        int offset=a.has("offset")?num(a.get("offset")):0;
        if (limit<1 || limit>128 || offset<0 || offset>=MAX) throw fail("bad_filter");
        if (a.has("includeHidden") && (!reader.hidden || !a.get("includeHidden").isJsonPrimitive()
            || !a.getAsJsonPrimitive("includeHidden").isBoolean())) throw fail("bad_filter");
        boolean hidden=a.has("includeHidden") && a.get("includeHidden").getAsBoolean();
        String category=a.has("category")?key(a,"category").toString():null;
        var input=ingredient(access,a,"input");
        var output=ingredient(access,a,"output");
        var rows=new JsonArray();
        int scanned=0, matches=0;
        boolean more=false,partial=false;
        try {
            var index=reader.open.get();
            if (index==null) throw fail("viewer_not_ready");
            // Multiple JEI focuses form a union. Intersect by category AND object identity.
            // Display IDs can be missing, synthesized or shared by different recipes.
            var products=new IdentityHashMap<Object,Set<String>>();
            boolean both=input!=null && output!=null;
            if (both) try (var hits=index.find(output,false,category,hidden).limit(MAX+1)) {
                var it=hits.iterator();
                while (it.hasNext()) {
                    if (scanned>=MAX) {partial=true;break;}
                    var h=it.next(); ++scanned;
                    if (h.direct() && (category==null || category.equals(h.category())))
                        products.computeIfAbsent(h.recipe(),r->new HashSet<>()).add(h.category());
                }
            }
            if (!both || !products.isEmpty()) try (var hits=index.find(input!=null?input:output,input!=null,category,hidden).limit(MAX+1)) {
                var it=hits.iterator();
                int checked=0;
                while (it.hasNext()) {
                    if (checked++>=MAX) {partial=true;break;}
                    var h=it.next(); ++scanned;
                    if (!h.direct() || (category!=null && !category.equals(h.category()))) continue;
                    if (both && !products.getOrDefault(h.recipe(),Set.of()).contains(h.category())) continue;
                    if (matches++<offset) continue;
                    if (rows.size()>=limit) {more=true;break;}
                    rows.add(h.row());
                }
            }
        } catch (Fault e) { throw e; }
        catch (RuntimeException | LinkageError e) {throw fail("viewer_error");}
        return obj("source",viewer,"side","client","rows",rows,"scanned",scanned,
            "partial",partial,"nextOffset",more?offset+rows.size():null);
    }
}
