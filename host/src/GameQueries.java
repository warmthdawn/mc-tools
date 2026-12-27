package dev.mcbench;

import com.google.gson.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.concurrent.ConcurrentSkipListMap;
import net.minecraft.world.item.crafting.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import static dev.mcbench.Wire.*;

public final class GameQueries {
    private GameQueries(){}
    static boolean flag(JsonObject args,String key) {
        if(!args.has(key))return false;
        var value=args.get(key);
        if(!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isBoolean())throw fail("bad_"+key);
        return value.getAsBoolean();
    }

    // Only inspect an already selected implementation. A method marker is evidence
    // for this class, never a complete inventory of transformations or inherited hooks.
    private record Merged(List<String> names, boolean partial){}
    private static final ClassValue<Merged> MERGED=new ClassValue<>(){
        protected Merged computeValue(Class<?> type){
            var names=new TreeSet<String>();
            try{
                for(var method:type.getDeclaredMethods()){
                    for(var marker:method.getDeclaredAnnotations()){
                        var kind=marker.annotationType();
                        if(!kind.getName().equals("org.spongepowered.asm.mixin.transformer.meta.MixinMerged"))continue;
                        String name=(String)kind.getMethod("mixin").invoke(marker);
                        if(names.size()==64&&!names.contains(name))return new Merged(List.copyOf(names),true);
                        names.add(name);
                    }
                }
                return new Merged(List.copyOf(names),false);
            }catch(ReflectiveOperationException|RuntimeException|LinkageError|java.lang.annotation.AnnotationFormatError ex){
                return new Merged(List.copyOf(names),true);
            }
        }
    };
    static void mixins(Class<?> type,JsonObject row){
        var found=MERGED.get(type);
        row.add("mixedBy",JSON.toJsonTree(found.names));
        row.addProperty("mixinEvidence","runtime.MixinMerged");
        if(found.partial)row.addProperty("mixinsPartial",true);
    }
    public record RecipeSlot(Ingredient ingredient,JsonObject attributes){
        public RecipeSlot{Objects.requireNonNull(ingredient);}
    }
    record Reader(BiFunction<Recipe<?>,RecipeStacks,JsonObject> outcomes,
                          BiFunction<Recipe<?>,RecipeStacks,List<RecipeSlot>> slots){}
    private static final Map<String,Reader> recipeReaders=new ConcurrentSkipListMap<>();

    // Readers are registered by trusted mod adapters. They may only describe the supplied recipe.
    public static void registerRecipeReader(String key,Function<Recipe<?>,JsonObject> read){
        registerRecipeReader(key,(recipe,stacks)->read.apply(recipe));
    }
    public static void registerRecipeReader(String key,BiFunction<Recipe<?>,RecipeStacks,JsonObject> read){
        registerRecipeReader(key,read,null);
    }
    // A reader returns null for an unrelated recipe, an empty list for a
    // known zero-item recipe. Only materialize outputs after input filtering.
    public static void registerRecipeReader(String key,BiFunction<Recipe<?>,RecipeStacks,JsonObject> read,
                                            Function<Recipe<?>,List<RecipeSlot>> slots){
        if(!key.matches("[a-z0-9_]{1,64}")||recipeReaders.putIfAbsent(key,new Reader(Objects.requireNonNull(read),slots==null?null:(r,s)->slots.apply(r)))!=null)
            throw new IllegalArgumentException(key);
    }
    static boolean builtin(String id){return recipeReaders.containsKey(id);}
    static void includeBuiltins(Map<String,Reader> readers){readers.putAll(recipeReaders);}
    private static Map<String,Reader> readers(){
        var loaded=ProjectPlugins.active.recipes;
        return loaded.isEmpty()?recipeReaders:loaded;
    }
    static List<String> recipeSources(){return List.copyOf(readers().keySet());}

    // A dynamically registered recipe can have a usable result without a
    // registered serializer. Keep these two lookups independent of each other.
    static String recipeKey(Recipe<?> recipe,JsonObject row,String field){
        try{
            var key=field.equals("type")?BuiltInRegistries.f_256990_.m_7981_(recipe.m_6671_()):
                BuiltInRegistries.f_256769_.m_7981_(recipe.m_7707_());
            if(key!=null){
                String value=key.toString();
                row.addProperty(field,value);
                return value;
            }
            row.addProperty(field+"Error","unregistered");
        }catch(RuntimeException|LinkageError error){
            row.addProperty(field+"Error",error.getClass().getSimpleName());
        }
        row.addProperty("partial",true);
        return null;
    }

    // Positive proof only for the exact built-in implementations. A modded
    // subclass, serializer name, file layout or namespace cannot grant this.
    private static final Set<Class<?>> SINGLE=Set.of(ShapedRecipe.class,ShapelessRecipe.class,
        SmeltingRecipe.class,BlastingRecipe.class,SmokingRecipe.class,CampfireCookingRecipe.class,
        StonecutterRecipe.class,SmithingTransformRecipe.class);
    private static boolean noMergeMarkers(Class<?> type){
        var evidence=MERGED.get(type);
        return !evidence.partial&&evidence.names.isEmpty();
    }
    static boolean copiesBase(Recipe<?> recipe){
        return recipe.getClass()==SmithingTrimRecipe.class&&noMergeMarkers(recipe.getClass());
    }

    // Adapters may expose multiple advertised outcomes. Never call assemble(), matches() or roll().
    static void advertised(Recipe<?> recipe,net.minecraft.core.RegistryAccess access,JsonObject row,JsonObject result,RecipeStacks stacks){
        var items=new JsonArray();
        var fluids=new JsonArray();
        var fluidInputs=new JsonArray();
        var extra=new JsonObject();
        var sources=new JsonArray();
        boolean itemReader=false,fluidReader=false;
        JsonObject primary;
        try{
            primary=stacks.read(recipe.m_8043_(access));
        }catch(RuntimeException|LinkageError ex){
            // A broken primary accessor must not erase independent reader evidence.
            primary=obj("id",null,"count",0);
            row.addProperty("primaryError",ex.getClass().getSimpleName());
            result.addProperty("partial",true);
        }
        boolean preview=recipe instanceof SmithingTrimRecipe,copy=copiesBase(recipe);
        if(preview){
            row.add("preview",primary);
            row.addProperty("conditional",true);
            if(copy)sources.add("SmithingRecipe.base");
        }else row.add("result",primary);
        for(var reader:readers().entrySet()){
            try{
                var data=reader.getValue().outcomes().apply(recipe,stacks);
                if(data==null)continue;
                if(flag(data,"partial"))result.addProperty("partial",true);
                if(data.has("outputs")||data.has("fluids")){
                    sources.add(reader.getKey());
                    for(String field:List.of("outputs","fluids")){
                        var out=field.equals("outputs")?items:fluids;
                        if(!data.has(field))continue;
                        for(var entry:data.getAsJsonArray(field)){
                            if(out.size()==128){result.addProperty("partial",true);break;}
                            var value=entry.getAsJsonObject();
                            if(!value.has("id")||value.get("id").isJsonNull()){
                                result.addProperty("partial",true);
                                continue;
                            }
                            str(value,"id");
                            out.add(value);
                        }
                        if(out==items)itemReader=true;
                        else fluidReader=true;
                    }
                }
                // Missing input data and an explicitly empty input list have different meanings.
                if(data.has("fluidInputs")){
                    var listed=data.getAsJsonArray("fluidInputs");
                    row.add("fluidInputs",fluidInputs);
                    boolean incomplete=flag(data,"fluidInputsPartial");
                    for(var element:listed){
                        if(fluidInputs.size()>=128){incomplete=true;break;}
                        var entry=element.getAsJsonObject();
                        var input=id(entry,"id");
                        int slot=number(entry,"slot",-1,127),amount=number(entry,"amount",-1,Integer.MAX_VALUE);
                        if(slot<0||amount<0){incomplete=true;continue;}
                        var hit=obj("source",reader.getKey(),"slot",slot,"id",input.toString(),"amount",amount);
                        for(String key:List.of("hasNbt","snbt","nbtOmitted","perTick","chance","maxChance","tierChanceBoost"))
                            if(entry.has(key))hit.add(key,entry.get(key));
                        fluidInputs.add(hit);
                    }
                    if(incomplete)row.addProperty("fluidInputsPartial",true);
                }
                var attributes=data.deepCopy();
                attributes.remove("fluidInputs");
                attributes.remove("fluidInputsPartial");
                attributes.remove("outputs");
                attributes.remove("fluids");
                extra.add(reader.getKey(),attributes);
            }catch(RuntimeException|LinkageError e){
                result.addProperty("partial",true);
                row.addProperty("fluidInputsPartial",true);
                extra.add(reader.getKey(),obj("detailError",e.getClass().getSimpleName()));
            }
        }
        // A fluid-only reader or a reader of secondary items cannot hide the
        // advertised primary result. Prefer the richer row for the same item.
        boolean hasPrimary=!preview&&!primary.get("id").isJsonNull(),listed=false;
        if(preview&&!copy&&!itemReader)result.addProperty("partial",true);
        boolean fixed=hasPrimary&&SINGLE.contains(recipe.getClass())&&noMergeMarkers(recipe.getClass())&&
            sources.isEmpty()&&!row.has("fluidInputs")&&!row.has("fluidInputsPartial");
        for(var item:items)if(primary.get("id").equals(item.getAsJsonObject().get("id"))){listed=true;break;}
        if(hasPrimary&&!listed){
            if(items.size()==128){items.remove(127);result.addProperty("partial",true);}
            items.add(primary);
            sources.add("recipe.result");
        }
        row.add("outputCoverage",obj("items",itemReader?"reader":copy?"base":fixed?"single":hasPrimary?"primary":"none",
            "fluids",fluidReader?"reader":fixed||copy?"empty":"none"));
        if((fixed||copy)&&!row.has("fluidInputs"))row.add("fluidInputs",new JsonArray());
        row.add("outputs",items);
        row.add("fluids",fluids);
        row.add("outputSources",sources);
        if(extra.size()!=0)row.add("extensions",extra);
    }
    static final List<String> SERVER=List.of("server.recipe",
        "server.mods","server.resource","server.packs","server.command","server.functions");
    static ResourceLocation id(JsonObject a,String key){
        String s=str(a,key);
        if(s.length()>512||!s.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")||s.contains(".."))throw fail("bad_"+key);
        return Objects.requireNonNull(ResourceLocation.m_135820_(s));
    }
    static int number(JsonObject a,String key,int fallback,int max){
        int n=a.has(key)?num(a.get(key)):fallback;
        if(n<0||n>max)throw fail("bad_"+key);
        return n;
    }
    static final class Page {
        final String exact,query;
        final int offset,limit;
        final JsonArray rows=new JsonArray();
        int matches,scanned,skipped;
        boolean more;
        Page(JsonObject a){
            offset=number(a,"offset",0,131071);
            limit=number(a,"limit",16,128);
            if(limit<1)throw fail("bad_limit");
            exact=a.has("id")?str(a,"id"):null;
            query=a.has("text")?str(a,"text").toLowerCase(Locale.ROOT):"";
        }
        boolean match(String key,String text){
            return (exact==null||exact.equals(key)) && (query.isEmpty()||text.toLowerCase(Locale.ROOT).contains(query));
        }
        boolean offer(String key,String text,JsonObject obj){
            if(++scanned>131072){skipped++;return false;}
            if(match(key,text)&&matches++>=offset){
                if(rows.size()==limit){more=true;return false;}
                rows.add(obj);
            }
            return true;
        }
        JsonObject result(String source){
            return obj("source",source,"rows",rows,"partial",skipped>0,"scanned",scanned,"skipped",skipped,
                       "nextOffset",more?offset+rows.size():null);
        }
    }
    static JsonObject resource(ResourceManager manager,JsonObject a,String side){
        var key=id(a,"id");
        for(var segment:key.m_135815_().split("/",-1))
            if(segment.isEmpty()||segment.equals("."))throw fail("bad_id");
        boolean read=flag(a,"content");
        var selected=manager.m_213713_(key);
        var stack=manager.m_213829_(key).stream().map(x->x.m_215506_()).toList();
        var result=obj("source",side+".resourceManager","id",key.toString(),"found",selected.isPresent(),
            "selected",selected.map(res->res.m_215506_()).orElse(null),"stack",stack);
        if(!read||selected.isEmpty())return result;
        final int max=256*1024;
        try(var input=selected.get().m_215507_()){
            var bytes=input.readNBytes(max+1);
            if(bytes.length>max){
                result.addProperty("skipped","too_large");
                result.addProperty("maxBytes",max);
            }else{
                result.addProperty("bytes",bytes.length);
                result.addProperty("sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
                var text=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                if(text.indexOf(0)>=0)result.addProperty("skipped","binary");
                else result.addProperty("content",text);
            }
        }catch(CharacterCodingException e){result.addProperty("skipped","not_utf8");}
        catch(IOException e){result.addProperty("skipped","read_failed");}
        catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        result.addProperty("partial",result.has("skipped"));
        return result;
    }
    static JsonObject packs(ResourceManager manager,JsonObject a,String side){
        var page=new Page(a);
        try(var packs=manager.m_7536_()){
            var it=packs.iterator();
            while(it.hasNext()){
                var entry=it.next();
                String id=entry.m_5542_();
                if(!page.offer(id,id,obj("id",id,"implementation",entry.getClass().getName())))break;
            }
        }
        return page.result(side+".resourceManager");
    }
    static JsonObject mods(JsonObject a,String side){
        var page=new Page(a);
        for(var mod:ModList.get().getMods()){
            var id=mod.getModId();
            if(!page.offer(id,id+" "+mod.getDisplayName(),obj("id",id,"name",mod.getDisplayName(),
                "version",mod.getVersion().toString(),"file",mod.getOwningFile().getFile().getFileName())))break;
        }
        return page.result(side+".modList");
    }

    public static JsonObject stack(ItemStack stack){
        if(stack.m_41619_())return obj("id",null,"count",0);
        return obj("id",BuiltInRegistries.f_257033_.m_7981_(stack.m_41720_()).toString(),"count",stack.m_41613_());
    }
    // Keep the regular query compact. Details share one bounded SNBT budget
    // across item slots, reader contributions and fluid stacks for this recipe.
    public static final class RecipeStacks {
        private final JsonObject flags;
        private int remaining=32768;
        private List<Ingredient> inputs;
        private List<RecipeSlot> slots;
        String inputSource,recipeId;
        final Map<Object,Object> pluginResults=new IdentityHashMap<>();
        private final net.minecraft.core.RegistryAccess access;
        RecipeStacks(JsonObject flags,net.minecraft.core.RegistryAccess access){this.flags=flags;this.access=access;}
        List<Ingredient> ingredients(Recipe<?> recipe){
            if(inputs!=null)return inputs;
            for(var reader:readers().entrySet()){
                var read=reader.getValue().slots();
                if(read==null)continue;
                var list=read.apply(recipe,this);
                if(list==null)continue;
                if(slots!=null)throw fail("ambiguous_ingredient_reader");
                inputSource=reader.getKey();
                slots=list;
            }
            inputs=slots==null?recipe.m_7527_():slots.stream().limit(129).map(RecipeSlot::ingredient).toList();
            return inputs;
        }
        void annotate(JsonObject row,int index){
            if(slots==null)return;
            row.addProperty("reader",inputSource);
            var attrs=slots.get(index).attributes();
            if(attrs!=null&&attrs.size()!=0)row.add("attributes",attrs);
        }
        public JsonObject read(ItemStack value){
            return tag(stack(value),Platform.itemData(value,access));
        }
        public JsonObject tag(JsonObject row,CompoundTag tag){
            if(tag==null)return row;
            row.addProperty("hasNbt",true);
            if(flags==null)return row;
            if(remaining>0&&tag.m_263179_()<=131072){
                String text=tag.toString();
                int bytes=text.getBytes(StandardCharsets.UTF_8).length;
                if(bytes<=remaining){
                    remaining-=bytes;
                    row.addProperty("snbt",text);
                    return row;
                }
            }
            flags.addProperty("partial",true);
            row.addProperty("nbtOmitted",true);
            return row;
        }
    }
    static void recipeDetails(Recipe<?> recipe,net.minecraft.core.RegistryAccess access,JsonObject row,JsonObject flags,RecipeStacks stacks){
        try{
            row.addProperty("special",recipe.m_5598_());
            if(recipe instanceof ShapedRecipe shaped){
                row.addProperty("width",shaped.m_44220_());
                row.addProperty("height",shaped.m_44221_());
            }
            if(recipe instanceof AbstractCookingRecipe cooking)row.addProperty("duration",cooking.m_43753_());
        }catch(RuntimeException|LinkageError error){
            row.addProperty("detailError",error.getClass().getSimpleName());
            flags.addProperty("partial",true);
        }
        if(flag(row,"fluidInputsPartial"))flags.addProperty("partial",true);
        try{RecipeInputs.describe(recipe,access,row,flags,stacks);}
        catch(RuntimeException|LinkageError error){
            row.addProperty("inputSource","unavailable");
            row.addProperty("inputError",error.getClass().getSimpleName());
            flags.addProperty("partial",true);
        }
        if(flag(flags,"partial"))row.addProperty("partial",true);
    }
    static JsonObject recipe(net.minecraft.world.item.crafting.RecipeManager manager,net.minecraft.core.RegistryAccess access,JsonObject a){
        var key=id(a,"id");
        var rows=new JsonArray();
        var recipe=Platform.recipe(manager,key);
        var result=obj("source","server.recipeManager","view","advertised","partial",false);
        if(recipe!=null){
            var row=obj("id",key.toString(),"implementation",recipe.getClass().getName());
            if(flag(a,"mixins"))mixins(recipe.getClass(),row);
            recipeKey(recipe,row,"type");
            recipeKey(recipe,row,"serializer");
            if(flag(row,"partial"))result.addProperty("partial",true);
            var stacks=new RecipeStacks(result,access);
            stacks.recipeId=key.toString();
            advertised(recipe,access,row,result,stacks);
            recipeDetails(recipe,access,row,result,stacks);
            rows.add(row);
        }
        result.add("rows",rows);
        return result;
    }
    static JsonObject command(MinecraftServer server,JsonObject a){
        String line=a.has("text")?str(a,"text"):"";
        if(line.startsWith("/"))line=line.substring(1);
        if(line.length()>4096 || line.contains("\n"))throw fail("bad_command");
        var dispatcher=server.m_129892_().m_82094_();
        var source=server.m_129893_();
        var parse=dispatcher.parse(line,source);
        var node=parse.getContext().getLastChild().getNodes();
        var parent=node.isEmpty()?dispatcher.getRoot():node.get(node.size()-1).getNode();
        // Only describe registered grammar. Live completions can reveal players and coordinates.
        return obj("source","server.brigadier","permission","console","input",line,
            "partial",parent.getChildren().size()>128,
            "children",parent.getChildren().stream().limit(128).map(n->n.getUsageText()).toList(),
            "usage",dispatcher.getSmartUsage(parent,source).values().stream().limit(128).toList());
    }
    static JsonObject server(MinecraftServer server,ServerLevel level,String op,JsonObject a){
        return switch(op){
            case "server.recipe" -> recipe(level.m_7465_(),level.m_9598_(),a);
            case "server.mods" -> mods(a,"server");
            case "server.resource" -> resource(server.m_177941_(),a,"server");
            case "server.packs" -> packs(server.m_177941_(),a,"server");
            case "server.command" -> command(server,a);
            case "server.functions" -> {
                var page=new Page(a);
                for(var key:server.m_129890_().m_136130_()){
                    var text=key.toString();
                    if(!page.offer(text,text,obj("id",text)))break;
                }
                yield page.result("server.functionManager");
            }
            default -> throw fail("unsupported");
        };
    }
}
