package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import java.util.stream.Stream;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.SmithingRecipe;
import static dev.mcbench.Wire.*;

// Each request reads the current manager on its owning thread. The cursor is
// bound to the number of IDs visited, including sparse and unresolved pages.
final class RecipeSearch {
    static final Set<String> FILTERS=Set.of("type","serializer","input","output","details","unresolved");
    static boolean filtered(JsonObject a){return !Collections.disjoint(a.keySet(),FILTERS);}
    private final String type,serializer,output,review,fluidInput;
    private final RecipeInputs inputs;
    private final boolean fluid,details,mixins;
    private final Map<String,Integer> unresolved=new TreeMap<>();
    private final JsonArray rows=new JsonArray();
    private int skipped;
    private boolean partial;

    static String filter(JsonObject a,String field,String prefix){
        if(!a.has(field))return null;
        String value=str(a,field);
        if(!prefix.isEmpty()&&value.startsWith(prefix)&&value.indexOf(':',prefix.length())>=0)value=value.substring(prefix.length());
        return GameQueries.id(obj(field,value),field).toString();
    }

    private RecipeSearch(RegistryAccess access,JsonObject a){
        type=filter(a,"type","");
        serializer=filter(a,"serializer","");
        String raw=a.has("input")?str(a,"input"):"";
        boolean isFluid=raw.startsWith("fluid:")&&raw.indexOf(':',6)>=0;
        String input=filter(a,"input",isFluid?"fluid:":"#");
        fluidInput=isFluid?input:null;
        inputs=input==null||isFluid?null:new RecipeInputs(access,input,raw.startsWith("#"));
        output=filter(a,"output","fluid:");
        fluid=output!=null&&!output.equals(str(a,"output"));
        review=a.has("unresolved")?str(a,"unresolved"):null;
        details=GameQueries.flag(a,"details");
        mixins=GameQueries.flag(a,"mixins");
        if(review!=null&&(details||!review.matches("[A-Za-z0-9_$]{1,128}")||
            input==null&&output==null&&type==null&&serializer==null))throw fail("bad_filter");
    }

    private void unknown(JsonObject row,String reason){
        skipped++;
        unresolved.merge(reason,1,Integer::sum);
        if(reason.equals(review)&&row!=null){
            row.addProperty("reason",reason);
            rows.add(row);
        }
    }

    private boolean fluidMatches(JsonObject row,JsonObject expanded){
        if(expanded.has("fluidInputs")){
            for(var value:expanded.getAsJsonArray("fluidInputs")){
                var stack=value.getAsJsonObject();
                if(fluidInput.equals(str(stack,"id"))){
                    row.add("matchedInput",stack);
                    return true;
                }
            }
        }
        if(GameQueries.flag(expanded,"fluidInputsPartial"))unknown(row,"incomplete_fluid_inputs");
        else if(!expanded.has("fluidInputs"))unknown(row,"no_fluid_input_reader");
        return false;
    }

    private boolean outputMatches(JsonObject row,JsonObject expanded,boolean incomplete){
        var values=expanded.getAsJsonArray(fluid?"fluids":"outputs");
        for(var v:values){
            var item=v.getAsJsonObject();
            if(output.equals(str(item,"id"))){
                row.add("matchedOutput",item);
                return true;
            }
        }
        // A primary-only miss cannot disprove an unreported secondary result.
        var coverage=str(expanded.getAsJsonObject("outputCoverage"),fluid?"fluids":"items");
        if(incomplete)unknown(row,"incomplete_outputs");
        else if(coverage.equals("primary"))unknown(row,"primary_only");
        else if(coverage.equals("none"))unknown(row,fluid?"no_fluid_reader":"opaque_output");
        return false;
    }

    private void inspect(Recipe<?> recipe,RegistryAccess access,JsonObject row){
        var kind=GameQueries.recipeKey(recipe,row,"type");
        if(type!=null&&kind!=null&&!type.equals(kind))return;
        var codec=GameQueries.recipeKey(recipe,row,"serializer");
        if(serializer!=null&&codec!=null&&!serializer.equals(codec))return;
        String unavailable=type!=null&&kind==null?"type_unavailable":
            serializer!=null&&codec==null?"serializer_unavailable":null;
        var flags=new JsonObject();
        var stacks=new GameQueries.RecipeStacks(details?flags:null,access);
        stacks.recipeId=str(row,"id");
        if(inputs!=null){
            var reason=inputs.search(recipe,row,stacks,GameQueries.copiesBase(recipe)&&!fluid?output:null);
            if(reason!=null){unknown(row,unavailable==null?reason:unavailable);return;}
            if(!row.has("matchedInput"))return;
        }
        // A known input miss rules a recipe out independently of an unregistered
        // type. A possible match stays unresolved and never becomes a hit.
        if(unavailable!=null){unknown(row,unavailable);return;}
        if(review!=null&&output==null&&fluidInput==null)return;
        if(details||inputs!=null||fluidInput!=null||output!=null){
            var expanded=new JsonObject();
            GameQueries.advertised(recipe,access,expanded,flags,stacks);
            if(fluidInput!=null&&!fluidMatches(row,expanded))return;
            if(GameQueries.copiesBase(recipe)&&!fluid){
                var match=row.getAsJsonObject("matchedInput");
                String base=output;
                if(base==null&&match!=null&&match.has("role")&&"base".equals(str(match,"role")))
                    base=str(match,"id");
                if(base!=null&&RecipeInputs.acceptsBase(access,(SmithingRecipe)recipe,base)){
                    var item=obj("id",base,"count",1,"conditional",true);
                    expanded.getAsJsonArray("outputs").add(item);
                    expanded.add("result",item);
                }
            }
            boolean incomplete=GameQueries.flag(flags,"partial");
            if(output!=null&&!outputMatches(row,expanded,incomplete))return;
            if(expanded.has("conditional"))row.addProperty("conditional",true);
            if(row.has("matchedInput")&&row.has("matchedOutput")){
                String coverage=str(expanded.getAsJsonObject("outputCoverage"),"items");
                row.addProperty("relation",coverage.equals("single")?"single":
                    coverage.equals("base")?"base":"independent");
            }
            if(review!=null)return;
            if(fluidInput!=null&&GameQueries.flag(expanded,"fluidInputsPartial")){
                row.addProperty("fluidInputsPartial",true);
                flags.addProperty("partial",true);
            }
            if(details){
                for(var entry:expanded.entrySet())row.add(entry.getKey(),entry.getValue());
                GameQueries.recipeDetails(recipe,access,row,flags,stacks);
            }else{
                row.add("outputCoverage",expanded.get("outputCoverage"));
                row.add("outputSources",expanded.get("outputSources"));
                if(expanded.has("primaryError"))row.add("primaryError",expanded.get("primaryError"));
                if(row.has("matchedInput")&&output==null){
                    if(expanded.has("result"))row.add("result",expanded.get("result"));
                    // Keep summaries small. Reader outcomes are shown alongside the
                    // primary stack only when a reader actually described that domain.
                    var coverage=expanded.getAsJsonObject("outputCoverage");
                    for(String field:List.of("outputs","fluids")){
                        if(!"reader".equals(str(coverage,field.equals("outputs")?"items":"fluids")))continue;
                        var outcomes=expanded.getAsJsonArray(field);
                        var first=new JsonArray();
                        for(int i=0;i<Math.min(4,outcomes.size());i++)first.add(outcomes.get(i));
                        row.add(field,first);
                        if(first.size()<outcomes.size())row.addProperty(field+"Omitted",outcomes.size()-first.size());
                    }
                }
            }
            if(GameQueries.flag(flags,"partial")){partial=true;row.addProperty("partial",true);}
        }
        if(GameQueries.flag(row,"partial"))partial=true;
        rows.add(row);
    }

    static JsonObject find(RegistryAccess access,RecipeManager manager,JsonObject a){
        int offset=RecipeCursor.resume(manager,a);
        var query=new RecipeSearch(access,a);
        boolean plain=!filtered(a);
        var only=a.has("id")?GameQueries.id(a,"id"):null;
        String text=a.has("text")?str(a,"text"):"";
        int limit=GameQueries.number(a,"limit",query.details?4:16,query.details?16:128);
        int scanned=0;
        long yieldAfter=ProjectPlugins.active.recipes.isEmpty()?Long.MAX_VALUE:System.nanoTime()+20_000_000L;
        boolean more;
        try(var keys=only==null?manager.m_44073_():Stream.of(only)){
            var it=keys.skip(offset).iterator();
            while(it.hasNext()&&scanned<2048&&query.rows.size()<limit&&offset+scanned<RecipeCursor.MAX){
                var id=it.next();
                scanned++;
                if(!id.toString().contains(text))continue;
                var recipe=Platform.recipe(manager,id);
                if(recipe==null)continue;
                var row=new JsonObject();
                row.addProperty("id",id.toString());
                row.addProperty("implementation",recipe.getClass().getName());
                int before=query.rows.size();
                try{if(plain)query.rows.add(row);else query.inspect(recipe,access,row);}
                catch(RuntimeException|LinkageError ex){query.unknown(row,ex.getClass().getSimpleName());}
                if(query.rows.size()>before){
                    if(query.mixins)GameQueries.mixins(recipe.getClass(),row);
                    if(query.details&&(query.rows.size()>=4||recipe instanceof SmithingRecipe))break;
                }
                if(query.inputs!=null&&query.inputs.pageFull())break;
                if(System.nanoTime()>=yieldAfter)break;
            }
            more=it.hasNext();
        }
        if(more&&offset+scanned>=RecipeCursor.MAX){query.unknown(null,"scan_limit");more=false;}
        return obj("kind","recipe","source","server.recipeManager","view",query.review==null?"advertised":"unresolved",
            "offsetMode","recipeIds","scanned",scanned,"skipped",query.skipped,"unresolved",query.unresolved,
            "partial",query.partial||query.skipped>0,"nextOffset",more?offset+scanned:null,
            "nextCursor",more?RecipeCursor.next(manager,a,offset+scanned):null,"rows",query.rows);
    }
}
