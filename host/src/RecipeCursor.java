package dev.mcbench;

import com.google.gson.JsonObject;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import static dev.mcbench.Wire.*;

// Keep only one bounded, weak identity snapshot per live manager. A position
// alone cannot detect a data pack reload, a script replacement or reordering.
final class RecipeCursor {
    static final int MAX=131072;
    private static final Map<RecipeManager,RecipeCursor> tables=new WeakHashMap<>();
    private record Entry(ResourceLocation id,WeakReference<Recipe<?>> recipe){}
    private final List<Entry> order=new ArrayList<>();
    private final UUID generation=UUID.randomUUID();
    private final long reload=Controls.changes.get();

    private RecipeCursor(RecipeManager manager){
        try(var keys=manager.m_44073_()){
            keys.limit(MAX+1L).forEachOrdered(id->order.add(new Entry(id,
                new WeakReference<Recipe<?>>(manager.m_44043_(id).orElse(null)))));
        }
    }
    private boolean current(RecipeManager manager){
        if(reload!=Controls.changes.get())return false;
        try(var keys=manager.m_44073_()){
            var it=keys.limit(MAX+1L).iterator();
            for(var entry:order){
                if(!it.hasNext()||!entry.id.equals(it.next()))return false;
                var recipe=entry.recipe.get();
                if(recipe==null||recipe!=manager.m_44043_(entry.id).orElse(null))return false;
            }
            return !it.hasNext();
        }
    }
    // Page size may change across sparse reads. All other selectors are bound.
    private String token(JsonObject args,int position){
        var fields=new TreeMap<>(args.asMap());
        fields.keySet().removeAll(Set.of("cursor","offset","limit"));
        var material=generation+"|"+position+"|"+JSON.toJson(fields);
        return position+"."+UUID.nameUUIDFromBytes(material.getBytes(StandardCharsets.UTF_8));
    }
    static synchronized int resume(RecipeManager manager,JsonObject args){
        int requested=GameQueries.number(args,"offset",0,MAX-1);
        if(!args.has("cursor")){
            if(requested!=0)throw fail("recipe_cursor_required");
            return 0;
        }
        var token=str(args,"cursor");
        var table=tables.get(manager);
        int end=token.indexOf('.');
        if(end<1||end>6||!token.substring(0,end).matches("[0-9]+"))throw fail("invalid_cursor");
        int position=Integer.parseInt(token.substring(0,end));
        if(position<1||position>=MAX||requested!=0&&requested!=position)throw fail("invalid_cursor");
        if(table==null||!token.equals(table.token(args,position))||!table.current(manager))
            throw fail("stale_query");
        return position;
    }
    static synchronized String next(RecipeManager manager,JsonObject args,int position){
        var table=tables.get(manager);
        if(table==null||!args.has("cursor")&&!table.current(manager)){
            table=new RecipeCursor(manager);
            tables.put(manager,table);
        }
        return table.token(args,position);
    }
}
