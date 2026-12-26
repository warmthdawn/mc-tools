package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import java.util.stream.Stream;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import static dev.mcbench.Wire.*;

// Per-request scan over the current manager. The cursor counts IDs visited, not
// hits, so a sparse page never forces a second expansion of earlier ingredients.
final class RecipeSearch {
    static final Set<String> FILTERS=Set.of("type","serializer","input","output");
    static boolean filtered(JsonObject a){return !Collections.disjoint(a.keySet(),FILTERS);}
    final String type,serializer,input,output;
    final TagKey<Item> tag;
    final boolean fluid;
    final Map<String,Integer> unresolved=new TreeMap<>();
    int skipped;

    static String filter(JsonObject a,String field,String prefix){
        if(!a.has(field))return null;
        String value=str(a,field);
        if(!prefix.isEmpty()&&value.startsWith(prefix)&&value.indexOf(':',prefix.length())>=0)value=value.substring(prefix.length());
        return GameQueries.id(obj(field,value),field).toString();
    }

    RecipeSearch(JsonObject a){
        type=filter(a,"type","");
        serializer=filter(a,"serializer","");
        input=filter(a,"input","#");
        output=filter(a,"output","fluid:");
        fluid=output!=null&&!output.equals(str(a,"output"));
        tag=input!=null&&str(a,"input").startsWith("#")
            ?TagKey.m_203882_(Registries.f_256913_,ResourceLocation.m_135820_(input)):null;
        if(tag!=null&&BuiltInRegistries.f_257033_.m_203431_(tag).isEmpty())throw fail("unknown_tag");
    }
    private void unknown(String reason){
        skipped++;
        unresolved.merge(reason,1,Integer::sum);
    }

    private boolean inputMatches(Recipe<?> recipe){
        boolean incomplete=false;
        int slots=0,seen=0;
        for(var ingredient:recipe.m_7527_()){
            if(++slots>128){incomplete=true;break;}
            var choices=ingredient.m_43908_();
            if(choices.length==0&&!ingredient.m_43947_())incomplete=true;
            for(var stack:choices){
                if(++seen>8192){unknown("ingredient_limit");return false;}
                if(stack.m_41619_())continue;
                if(tag!=null?stack.m_204117_(tag)
                    :input.equals(BuiltInRegistries.f_257033_.m_7981_(stack.m_41720_()).toString()))return true;
            }
        }
        if(incomplete||slots==0)unknown("opaque_ingredients");
        return false;
    }

    private boolean outputMatches(Recipe<?> recipe,RegistryAccess access,JsonObject row){
        var expanded=new JsonObject();
        var flags=new JsonObject();
        GameQueries.outputs(recipe,access,expanded,flags);
        var values=expanded.getAsJsonArray(fluid?"fluids":"outputs");
        for(var v:values){
            var item=v.getAsJsonObject();
            if(!item.get("id").isJsonNull()&&output.equals(str(item,"id"))){
                row.add("matchedOutput",item);
                row.add("outputSources",expanded.get("outputSources"));
                row.add("outputCoverage",expanded.get("outputCoverage"));
                if(GameQueries.flag(flags,"partial"))unknown("incomplete_outputs");
                return true;
            }
        }
        // A positive hit on the primary item stands on its own. A miss on it
        // cannot disprove an unreported secondary output.
        var coverage=str(expanded.getAsJsonObject("outputCoverage"),fluid?"fluids":"items");
        if(GameQueries.flag(flags,"partial"))unknown("incomplete_outputs");
        else if(coverage.equals("primary"))unknown("primary_only");
        else if(coverage.equals("none"))unknown(fluid?"no_fluid_reader":"opaque_output");
        return false;
    }

    static JsonObject find(RegistryAccess access,RecipeManager manager,JsonObject a){
        var query=new RecipeSearch(a);
        var only=a.has("id")?GameQueries.id(a,"id"):null;
        String text=a.has("text")?str(a,"text"):"";
        int offset=GameQueries.number(a,"offset",0,131071);
        int limit=GameQueries.number(a,"limit",16,128);
        var rows=new JsonArray();
        int scanned=0;
        boolean more;
        try(var keys=only==null?manager.m_44073_():Stream.of(only)){
            var it=keys.skip(offset).iterator();
            while(it.hasNext() && scanned<2048 && rows.size()<limit && offset+scanned<131072){
                var id=it.next();
                scanned++;
                if(!id.toString().contains(text))continue;
                var recipe=manager.m_44043_(id).orElse(null);
                if(recipe==null)continue;
                try{
                    var type=GameQueries.typeOf(recipe);
                    if(query.type!=null&&!type.equals(query.type))continue;
                    var serializer=GameQueries.serializerOf(recipe);
                    if(query.serializer!=null&&!serializer.equals(query.serializer))continue;
                    var row=obj("id",id.toString(),"type",type,"serializer",serializer,
                        "implementation",recipe.getClass().getName());
                    if(query.input!=null&&!query.inputMatches(recipe))continue;
                    if(query.output!=null&&!query.outputMatches(recipe,access,row))continue;
                    if(GameQueries.flag(a,"mixins"))GameQueries.mixins(recipe.getClass(),row);
                    rows.add(row);
                }catch(RuntimeException|LinkageError ex){
                    query.unknown(ex.getClass().getSimpleName());
                }
            }
            more=it.hasNext();
        }
        if(more && offset+scanned>=131072){query.unknown("scan_limit");more=false;}
        return obj("kind","recipe","source","server.recipeManager","view","advertised",
            "offsetMode","recipeIds","scanned",scanned,"skipped",query.skipped,"unresolved",query.unresolved,
            "partial",query.skipped>0,"nextOffset",more?offset+scanned:null,"rows",rows);
    }
}
