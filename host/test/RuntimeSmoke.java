package dev.mcbench;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.minecraft.SharedConstants;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.*;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.*;
import net.minecraft.tags.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import static dev.mcbench.Wire.*;

// Standalone vanilla runtime with real built-in registries and resource listeners.
// Only the test JVM applies a temporary pack. No GUI, saves, Forge launcher or mod JARs.
public final class RuntimeSmoke {
    // Trim recipes read dynamic registries even when only asked for the preview stack.
    private static RegistryAccess registries(){
        var builtin=RegistryAccess.m_206165_(BuiltInRegistries.f_257047_);
        var needed=Set.of(Registries.f_266063_,Registries.f_266076_);
        var loaders=RegistryDataLoader.f_243803_.stream().filter(e->needed.contains(e.f_243794_())).toList();
        try(var pack=new MultiPackResourceManager(PackType.SERVER_DATA,List.of(new ServerPacksSource().m_246851_()))){
            var dynamic=RegistryDataLoader.m_247207_(pack,builtin,loaders);
            return new RegistryAccess.ImmutableRegistryAccess(java.util.stream.Stream.concat(
                builtin.m_206193_(),dynamic.m_206193_())).m_203557_();
        }
    }
    private static <T> void bind(RegistryAccess access,TagManager.LoadResult<T> result) {
        var registry=access.m_175515_(result.f_203928_());
        var values=new HashMap<TagKey<T>,List<Holder<T>>>();
        result.f_203929_().forEach((id,entries)->
            values.put(TagKey.m_203882_(result.f_203928_(),id),List.copyOf(entries)));
        registry.m_203652_(values);
    }
    private static void reload(RegistryAccess access,RecipeManager recipes,Path pack) {
        var packs=new ArrayList<PackResources>();
        packs.add(new ServerPacksSource().m_246851_());
        if (pack!=null) packs.add(new PathPackResources("lookup-demo",pack,false));
        var tags=new TagManager(access);
        try (var data=new MultiPackResourceManager(PackType.SERVER_DATA,packs)) {
            SimpleReloadInstance.m_10815_(data,List.of(tags,recipes),Runnable::run,Runnable::run,
                CompletableFuture.completedFuture(net.minecraft.util.Unit.INSTANCE)).m_7237_().join();
            for (var result:tags.m_203904_()) bind(access,result);
            var args=obj("id","demo:recipes/iron_from_stone.json","content",true);
            var selected=GameQueries.resource(data,args,"server");
            boolean expected=pack!=null&&Files.exists(pack.resolve("data/demo/recipes/iron_from_stone.json"));
            if(expected!=selected.get("found").getAsBoolean()||expected!=selected.has("content"))throw new AssertionError(selected);
            if(expected){
                if(!str(selected,"content").contains("minecraft:iron_ingot")||str(selected,"sha256").length()!=64
                    ||!str(selected,"selected").equals("lookup-demo"))throw new AssertionError(selected);
                var large=GameQueries.resource(data,obj("id","demo:extras/large.txt","content",true),"server");
                if(!"too_large".equals(str(large,"skipped"))||large.has("content"))throw new AssertionError(large);
                var invalid=GameQueries.resource(data,obj("id","demo:extras/test.bin","content",true),"server");
                if(!"not_utf8".equals(str(invalid,"skipped"))||invalid.has("content"))throw new AssertionError(invalid);
                var names=GameQueries.resource(data,obj("id","demo:extras/test.bin"),"server");
                if(names.has("content")||names.has("sha256"))throw new AssertionError(names);
            }
            try{
                GameQueries.resource(data,obj("id","demo:/relative.txt","content",true),"server");
                throw new AssertionError("invalid resource path");
            }catch(Fault e){if(!"bad_id".equals(e.getMessage()))throw e;}
        }
    }
    // Insert and replace a recipe in memory. There is no resource or script
    // to fall back to. Every search must observe the manager as it is now.
    private static void inMemoryRecipes(RegistryAccess access){
        var manager=new RecipeManager();
        var registry=access.m_175515_(Registries.f_256913_);
        var item=registry.m_7745_(ResourceLocation.m_135820_("minecraft:stone"));
        var ingredients=NonNullList.<Ingredient>m_122779_();
        ingredients.add(Ingredient.m_43929_(item));
        var key=ResourceLocation.m_135820_("runtime:temporary");
        var request=obj("kind","recipe","input","minecraft:stone","details",true);
        String previous=null;
        for(String product:List.of("minecraft:iron_ingot","minecraft:diamond")){
            var stack=new ItemStack(registry.m_7745_(ResourceLocation.m_135820_(product)));
            manager.m_44024_(List.of(new ShapelessRecipe(key,"",CraftingBookCategory.MISC,stack,ingredients)));
            var result=RuntimeSearch.find(access,manager,request);
            var row=result.getAsJsonArray("rows").get(0).getAsJsonObject();
            if(!str(row,"id").equals(key.toString())||!str(row.getAsJsonObject("result"),"id").equals(product)||
                !str(row.getAsJsonObject("matchedInput"),"id").equals("minecraft:stone")||
                row.getAsJsonArray("ingredients").size()!=1)throw new AssertionError(result);
            if(previous!=null&&!RuntimeSearch.find(access,manager,obj("kind","recipe","output",previous))
                .getAsJsonArray("rows").isEmpty())throw new AssertionError("stale output");
            previous=product;
        }
        manager.m_44024_(List.of());
        if(!RuntimeSearch.find(access,manager,request).getAsJsonArray("rows").isEmpty())
            throw new AssertionError("removed recipe still returned");
    }
    private static void expectFailure(String code,Runnable job){
        try{job.run();throw new AssertionError("Expected "+code);}
        catch(Fault e){if(!code.equals(e.getMessage()))throw e;}
    }
    private static void checkCursor(RegistryAccess access,RecipeManager recipes){
        var manager=new RecipeManager();
        var original=new ArrayList<Recipe<?>>();
        for(String id:List.of("stick","bread","chest","crafting_table","furnace","lever"))
            original.add(recipes.m_44043_(ResourceLocation.m_135820_("minecraft:"+id)).orElseThrow());
        for(boolean filtered:List.of(false,true)){
            var request=obj("kind","recipe","limit",2);
            if(filtered)request.addProperty("type","minecraft:crafting");
            manager.m_44024_(original);
            var first=RuntimeSearch.find(access,manager,request);
            var next=request.deepCopy();
            next.addProperty("limit",8);
            next.addProperty("cursor",str(first,"nextCursor"));
            var second=RuntimeSearch.find(access,manager,next);
            if(second.getAsJsonArray("rows").size()!=4||!second.get("nextCursor").isJsonNull())
                throw new AssertionError(second);
            expectFailure("recipe_cursor_required",()->RuntimeSearch.find(access,manager,obj("kind","recipe","offset",2)));
            var changed=next.deepCopy();
            changed.addProperty("text","bread");
            expectFailure("stale_query",()->RuntimeSearch.find(access,manager,changed));
            var remove=new ArrayList<>(original);
            var front=manager.m_44073_().findFirst().orElseThrow();
            remove.remove(manager.m_44043_(front).orElseThrow());
            manager.m_44024_(remove);
            expectFailure("stale_query",()->RuntimeSearch.find(access,manager,next));
            manager.m_44024_(original);
            next.addProperty("cursor",str(RuntimeSearch.find(access,manager,request),"nextCursor"));
            var sameIds=new ArrayList<>(original);
            var old=sameIds.get(0);
            sameIds.set(0,new ShapelessRecipe(old.m_6423_(),"",CraftingBookCategory.MISC,
                sameIds.get(1).m_8043_(access),old.m_7527_()));
            var before=manager.m_44073_().toList();
            manager.m_44024_(sameIds);
            if(!before.equals(manager.m_44073_().toList()))throw new AssertionError("same ID order expected");
            expectFailure("stale_query",()->RuntimeSearch.find(access,manager,next));
        }
    }
    private static void checkStackDetails(RegistryAccess access){
        var reg=access.m_175515_(Registries.f_256913_);
        var manager=new RecipeManager();
        var ing=NonNullList.<Ingredient>m_122779_();
        ing.add(Ingredient.m_43929_(reg.m_7745_(ResourceLocation.m_135820_("minecraft:stone"))));
        ing.add(Ingredient.f_43901_);
        ing.add(Ingredient.m_43929_(reg.m_7745_(ResourceLocation.m_135820_("minecraft:gold_ingot"))));
        var id=ResourceLocation.m_135820_("runtime:pattern");
        var search=obj("kind","recipe","output","minecraft:potion");
        for(int i=0;i<4;i++){
            var item=new ItemStack(reg.m_7745_(ResourceLocation.m_135820_("minecraft:potion")));
            String tag=i==3?"x".repeat(40000):i==2?"minecraft:healing":"minecraft:water";
            item.m_41784_().m_128359_("Potion",tag);
            var recipe=new ShapedRecipe(id,"",CraftingBookCategory.MISC,i==0?1:3,i==0?3:1,ing,item);
            manager.m_44024_(List.of(recipe));
            var summary=RuntimeSearch.find(access,manager,search);
            if(!summary.toString().contains("hasNbt")||summary.toString().contains("snbt"))throw new AssertionError(summary);
            var query=search.deepCopy();query.addProperty("details",true);
            for(var page:List.of(GameQueries.recipe(manager,access,obj("id",id.toString())),
                    RuntimeSearch.find(access,manager,query))){
                var row=page.getAsJsonArray("rows").get(0).getAsJsonObject();
                var result=row.getAsJsonObject("result");
                if(num(row.get("width"))!=recipe.m_44220_()||num(row.get("height"))!=recipe.m_44221_()||
                   !GameQueries.flag(row.getAsJsonArray("ingredients").get(1).getAsJsonObject(),"empty")||
                   GameQueries.flag(page,"partial")!=(i==3)||
                   (i==3?!GameQueries.flag(result,"nbtOmitted"):!str(result,"snbt").contains(tag)))
                    throw new AssertionError(page);
            }
        }
    }
    private static void checkOutcomes(RegistryAccess access,RecipeManager recipes){
        var id=ResourceLocation.m_135820_("minecraft:sentry_armor_trim_smithing_template_smithing_trim");
        var trim=(SmithingTrimRecipe)recipes.m_44043_(id).orElseThrow();
        var items=access.m_175515_(Registries.f_256913_);
        java.util.function.Function<String,ItemStack> sample=name->
            new ItemStack(items.m_7745_(ResourceLocation.m_135820_("minecraft:"+name)));
        // Only this test executes one known vanilla recipe in an isolated container.
        var grid=new net.minecraft.world.SimpleContainer(sample.apply("sentry_armor_trim_smithing_template"),
            sample.apply("diamond_chestplate"),sample.apply("iron_ingot"));
        if(!trim.m_5818_(grid,null))throw new AssertionError("trim fixture");
        var actual=GameQueries.stack(trim.m_5874_(grid,access));
        var shown=GameQueries.recipe(recipes,access,obj("id",id.toString())).getAsJsonArray("rows").get(0).getAsJsonObject();
        if(shown.has("result")||!shown.getAsJsonArray("outputs").isEmpty()||
           !str(shown.getAsJsonObject("preview"),"id").equals("minecraft:iron_chestplate"))throw new AssertionError(shown);
        var wrong=RuntimeSearch.find(access,recipes,obj("kind","recipe","id",id.toString(),
            "input","minecraft:diamond_chestplate","output","minecraft:iron_chestplate"));
        if(!wrong.getAsJsonArray("rows").isEmpty()||GameQueries.flag(wrong,"partial"))throw new AssertionError(wrong);
        for(String input:List.of("minecraft:diamond_chestplate","minecraft:iron_ingot","#minecraft:trimmable_armor")){
            var result=RuntimeSearch.find(access,recipes,obj("kind","recipe","id",id.toString(),
                "input",input,"output","minecraft:diamond_chestplate","details",true));
            var row=result.getAsJsonArray("rows").get(0).getAsJsonObject();
            if(!GameQueries.flag(row,"conditional")||!str(row,"relation").equals("base")||
                !str(row.getAsJsonObject("matchedOutput"),"id").equals(str(actual,"id")))
                throw new AssertionError(result);
        }
        var stick=RuntimeSearch.find(access,recipes,obj("kind","recipe","output","minecraft:stick","limit",128));
        if(stick.getAsJsonArray("rows").size()!=2||num(stick.get("skipped"))>=30||
            !stick.getAsJsonObject("unresolved").has("opaque_output"))throw new AssertionError(stick);

        // A custom implementation can use a vanilla serializer. Its advertised
        // primary alone gives no evidence about the existence of a by-product.
        var other=new RecipeManager();
        var ing=NonNullList.<Ingredient>m_122779_();
        ing.add(Ingredient.m_43929_(sample.apply("stone").m_41720_()));
        other.m_44024_(List.of(new ShapelessRecipe(ResourceLocation.m_135820_("runtime:custom"),
            "",CraftingBookCategory.MISC,sample.apply("stone"),ing){}));
        var miss=RuntimeSearch.find(access,other,obj("kind","recipe","output","minecraft:stick"));
        if(!miss.getAsJsonObject("unresolved").has("primary_only"))throw new AssertionError(miss);
        var hit=RuntimeSearch.find(access,other,obj("kind","recipe","input","minecraft:stone","output","minecraft:stone"));
        if(!str(hit.getAsJsonArray("rows").get(0).getAsJsonObject(),"relation").equals("independent"))
            throw new AssertionError(hit);
        var missing=ResourceLocation.m_135820_("runtime:missing_serializer");
        var local=ResourceLocation.m_135820_("runtime:local_type");
        other.m_44024_(List.of(
            new ShapelessRecipe(missing,"",CraftingBookCategory.MISC,sample.apply("stone"),ing){
                @Override public RecipeSerializer<?> m_7707_(){throw new IllegalStateException();}
            },
            new ShapelessRecipe(local,"",CraftingBookCategory.MISC,sample.apply("stone"),ing){
                private final RecipeType<?> localType=new RecipeType<ShapelessRecipe>(){};
                @Override public RecipeType<?> m_6671_(){return localType;}
            }));
        var usable=RuntimeSearch.find(access,other,obj("kind","recipe","input","minecraft:stone",
            "output","minecraft:stone","details",true));
        if(usable.getAsJsonArray("rows").size()!=2||!GameQueries.flag(usable,"partial")||num(usable.get("skipped"))!=0)
            throw new AssertionError(usable);
        for(var field:List.of("type","serializer")){
            boolean isType=field.equals("type");
            var q=obj("kind","recipe",field,isType?"minecraft:crafting":"minecraft:crafting_shapeless");
            var filtered=RuntimeSearch.find(access,other,q);
            if(filtered.getAsJsonArray("rows").size()!=1||num(filtered.get("skipped"))!=1)throw new AssertionError(filtered);
            q.addProperty("unresolved",field+"_unavailable");
            var pending=RuntimeSearch.find(access,other,q).getAsJsonArray("rows");
            var key=isType?local:missing;
            if(pending.size()!=1||!str(pending.get(0).getAsJsonObject(),"id").equals(key.toString()))
                throw new AssertionError(pending);
            var info=GameQueries.recipe(other,access,obj("id",key.toString())).getAsJsonArray("rows").get(0).getAsJsonObject();
            if(!GameQueries.flag(info,"partial")||!info.has(isType?"serializer":"type")||
                !str(info,field+"Error").equals(isType?"unregistered":"IllegalStateException"))
                throw new AssertionError(info);
        }
        for(String item:List.of("minecraft:dirt","minecraft:stone")){
            var scoped=RuntimeSearch.find(access,other,obj("kind","recipe","type","minecraft:crafting","input",item));
            if(num(scoped.get("skipped"))!=(item.endsWith("stone")?1:0))throw new AssertionError(scoped);
        }
        // A subclass can change assembly without overriding the vanilla preview.
        var customId=ResourceLocation.m_135820_("runtime:custom_trim");
        other.m_44024_(List.of(new SmithingTrimRecipe(customId,ing.get(0),ing.get(0),ing.get(0)){}));
        var custom=GameQueries.recipe(other,access,obj("id",customId.toString()));
        var detail=custom.getAsJsonArray("rows").get(0).getAsJsonObject();
        if(!detail.has("preview")||detail.has("result")||!GameQueries.flag(custom,"partial"))
            throw new AssertionError(custom);
        for(String target:List.of("minecraft:iron_chestplate","minecraft:stone")){
            var uncertain=RuntimeSearch.find(access,other,obj("kind","recipe","output",target));
            if(!uncertain.getAsJsonArray("rows").isEmpty()||num(uncertain.get("skipped"))!=1)
                throw new AssertionError(uncertain);
        }
    }
    private static void checkInputs(RegistryAccess access,RecipeManager manager){
        var ore=RuntimeSearch.find(access,manager,obj("kind","recipe","input","minecraft:netherite_ingot",
            "type","minecraft:smithing","limit",128));
        if(ore.getAsJsonArray("rows").size()!=25||GameQueries.flag(ore,"partial"))throw new AssertionError(ore);
        for(var match:ore.getAsJsonArray("rows")){
            var data=match.getAsJsonObject().getAsJsonObject("matchedInput");
            if(!str(data,"role").equals("addition")||!str(data,"source").equals("SmithingRecipe"))
                throw new AssertionError(data);
        }
        var shaped=RuntimeSearch.find(access,manager,obj("kind","recipe","id","minecraft:stick",
            "input","minecraft:oak_planks","details",true));
        var stick=shaped.getAsJsonArray("rows").get(0).getAsJsonObject();
        if(!str(stick.getAsJsonObject("result"),"id").equals("minecraft:stick")||
            stick.getAsJsonArray("ingredients").size()!=2)throw new AssertionError(stick);
        var oak=RuntimeSearch.find(access,manager,obj("kind","recipe","input","minecraft:oak_planks","limit",128));
        var unavailable=RuntimeSearch.find(access,manager,obj("kind","recipe","input","minecraft:oak_planks",
            "unresolved","opaque_ingredients","limit",128));
        if(oak.getAsJsonObject("unresolved").get("opaque_ingredients").getAsInt()!=13||
            unavailable.getAsJsonArray("rows").size()!=13||!str(unavailable,"view").equals("unresolved"))
            throw new AssertionError(unavailable);
        var empty=GameQueries.recipe(manager,access,obj("id","minecraft:armor_dye"));
        if(!GameQueries.flag(empty,"partial")||!"unavailable".equals(str(empty.getAsJsonArray("rows").get(0)
            .getAsJsonObject(),"inputSource")))throw new AssertionError(empty);
        var fluid=RuntimeSearch.find(access,manager,obj("kind","recipe","id","minecraft:stick","input","fluid:minecraft:water"));
        if(GameQueries.flag(fluid,"partial")||fluid.getAsJsonArray("rows").size()!=0)throw new AssertionError(fluid);
    }
    // No mod API is needed to exercise readers which expose different output domains.
    private static void checkMenuAndScreen(){
        var item=new CoreSurface.Stack("example:tool",1);
        var serverTag=new net.minecraft.nbt.CompoundTag();
        serverTag.m_128405_("damage",2);
        var clientTag=serverTag.m_6426_();
        clientTag.m_128405_("maxDamage",128);
        var different=clientTag.m_6426_();
        different.m_128405_("damage",3);
        var server=new MenuActions.Item(item,"server",serverTag);
        var client=new MenuActions.Item(item,"client",clientTag);
        var conflict=new MenuActions.Item(item,"changed",different);
        var empty=new MenuActions.Item(new CoreSurface.Stack(null,0),"",null);
        if(!server.sameVisible(client)||client.sameVisible(server)||server.sameVisible(conflict)
            ||server.sameVisible(empty)||server.equals(client))throw new AssertionError("shared tag checks");
        var before=new MenuActions.Signature(List.of(server,client,empty),empty);
        var refill=new MenuActions.Signature(List.of(server,empty,client),empty);
        if(!before.diff(refill).changed().equals(List.of(1,2))||before.diff(refill).cursorChanged()
            ||!before.diff(before).changed().isEmpty()||before.confirmed(0,before,refill))
            throw new AssertionError("refilled output requires a server packet receipt");
        var widgets=List.of(obj("kind","label","label","smelting","ref","w1"),
            obj("kind","button","label","Smelting","ref","u2"),obj("kind","button","label","Smelting II","ref","u3"));
        var view=ScreenReaders.page(obj("widgets",widgets),obj("text","smelting","kind","button","offset",1,"limit",1)).getAsJsonObject();
        if(num(view.getAsJsonObject("page").get("matched"))!=2||
            !str(view.getAsJsonArray("widgets").get(0).getAsJsonObject(),"ref").equals("u3"))
            throw new AssertionError(view);
    }
    private static void checkReaders(RegistryAccess access,RecipeManager recipes){
        var opaque=recipes.m_44043_(ResourceLocation.m_135820_("minecraft:armor_dye")).orElseThrow();
        var blank=recipes.m_44043_(ResourceLocation.m_135820_("minecraft:book_cloning")).orElseThrow();
        var sample=BuiltInRegistries.f_257033_.m_7745_(ResourceLocation.m_135820_("minecraft:quartz"));
        var itemSlot=new GameQueries.RecipeSlot(Ingredient.m_43929_(sample),obj("count",3,"perTick",true));
        GameQueries.registerRecipeReader("test_slots",(r,s)->r==opaque?
            obj("outputs",List.of(obj("id","minecraft:glass","count",4))):null,
            r->r==opaque?List.of(itemSlot):r==blank?List.of():null);
        var input=RuntimeSearch.find(access,recipes,obj("kind","recipe","id","minecraft:armor_dye",
            "input","minecraft:quartz","output","minecraft:glass","details",true));
        var row=input.getAsJsonArray("rows").get(0).getAsJsonObject();
        if(GameQueries.flag(input,"partial")||!"test_slots".equals(str(row,"inputSource"))||
            num(row.getAsJsonObject("matchedInput").getAsJsonObject("attributes").get("count"))!=3||
            num(row.getAsJsonObject("matchedOutput").get("count"))!=4)throw new AssertionError(input);
        var none=RuntimeSearch.find(access,recipes,obj("kind","recipe","id","minecraft:book_cloning","input","minecraft:quartz"));
        if(num(none.get("skipped"))!=0||none.getAsJsonArray("rows").size()!=0)throw new AssertionError(none);
        var iron=obj("kind","recipe","id","demo:iron_from_stone","output","minecraft:iron_ingot");
        var water=obj("kind","recipe","id","demo:iron_from_stone","output","fluid:minecraft:water");
        var gold=obj("kind","recipe","id","demo:iron_from_stone","output","minecraft:gold_ingot");
        var hit=RuntimeSearch.find(access,recipes,iron);
        if(hit.getAsJsonArray("rows").size()!=1||GameQueries.flag(hit,"partial"))throw new AssertionError(hit);
        var dry=RuntimeSearch.find(access,recipes,water);
        if(GameQueries.flag(dry,"partial")||dry.getAsJsonArray("rows").size()!=0)throw new AssertionError(dry);

        GameQueries.registerRecipeReader("fluid_only",r->obj("fluids",List.of(obj("id","minecraft:water","amount",1))));
        var both=GameQueries.recipe(recipes,access,obj("id","demo:iron_from_stone")).getAsJsonArray("rows").get(0).getAsJsonObject();
        if(!both.getAsJsonObject("outputCoverage").equals(obj("items","primary","fluids","reader"))||
            both.getAsJsonArray("outputs").size()!=1||both.getAsJsonArray("fluids").size()!=1)throw new AssertionError(both);
        var wet=RuntimeSearch.find(access,recipes,water);
        if(wet.getAsJsonArray("rows").size()!=1||GameQueries.flag(wet,"partial"))throw new AssertionError(wet);
        if(!RuntimeSearch.find(access,recipes,gold).getAsJsonObject("unresolved").has("primary_only"))
            throw new AssertionError("Fluid reader masked limited item coverage");

        GameQueries.registerRecipeReader("secondary",r->obj("outputs",List.of(obj("id","minecraft:gold_ingot","count",1,"chance",0.0))));
        for(var request:List.of(iron,gold)){
            var found=RuntimeSearch.find(access,recipes,request);
            if(found.getAsJsonArray("rows").size()!=1||GameQueries.flag(found,"partial"))throw new AssertionError(found);
        }
        GameQueries.registerRecipeReader("water_slot",r->obj("fluidInputs",List.of(
            obj("id","minecraft:water","slot",2,"amount",250)),"fluidInputsPartial",true));
        var byFluid=RuntimeSearch.find(access,recipes,obj("kind","recipe","id","demo:iron_from_stone",
            "input","fluid:minecraft:water","output","minecraft:iron_ingot"));
        var slot=byFluid.getAsJsonArray("rows").get(0).getAsJsonObject().getAsJsonObject("matchedInput");
        if(!str(slot,"source").equals("water_slot")||slot.get("amount").getAsInt()!=250||
            !GameQueries.flag(byFluid,"partial"))throw new AssertionError(byFluid);
        var other=RuntimeSearch.find(access,recipes,obj("kind","recipe","id","demo:iron_from_stone",
            "input","fluid:minecraft:lava"));
        if(!other.getAsJsonObject("unresolved").has("incomplete_fluid_inputs"))throw new AssertionError(other);
        if(GameQueries.flag(RuntimeSearch.find(access,recipes,gold),"partial"))
            throw new AssertionError("incomplete fluid inputs must not mask item output coverage");

        GameQueries.registerRecipeReader("failing",r->{throw new IllegalStateException();});
        var partial=RuntimeSearch.find(access,recipes,gold);
        if(partial.getAsJsonArray("rows").size()!=1||!GameQueries.flag(partial,"partial")||
            num(partial.get("skipped"))!=0||partial.getAsJsonObject("unresolved").size()!=0)
            throw new AssertionError(partial);
        var otherProduct=RuntimeSearch.find(access,recipes,obj("kind","recipe","id","demo:iron_from_stone",
            "output","minecraft:potato"));
        if(!otherProduct.getAsJsonObject("unresolved").has("incomplete_outputs"))throw new AssertionError(otherProduct);
    }
    public static void main(String[] args) throws Exception {
        var output=System.out;
        var errors=System.err;
        Thread.currentThread().setUncaughtExceptionHandler((thread,error)->error.printStackTrace(errors));
        SharedConstants.m_142977_();
        Bootstrap.m_135870_();
        var access=registries();
        var recipes=new RecipeManager();
        var pack=Path.of("demo");
        var recipe=pack.resolve("data/demo/recipes/iron_from_stone.json");
        var tag=pack.resolve("data/demo/tags/items/test.json");
        Files.createDirectories(recipe.getParent());
        Files.createDirectories(tag.getParent());
        var extras=Files.createDirectories(pack.resolve("data/demo/extras"));
        Files.write(extras.resolve("test.bin"),new byte[]{(byte)0xff});
        Files.write(extras.resolve("large.txt"),new byte[256*1024+1]);
        Files.writeString(recipe,"""
          {"type":"minecraft:smelting","ingredient":{"item":"minecraft:stone"},
           "result":"minecraft:iron_ingot","experience":0,"cookingtime":10}
          """, StandardOpenOption.CREATE_NEW);
        Files.writeString(tag,"""
          {"values":["minecraft:iron_ingot","minecraft:quartz"]}
          """, StandardOpenOption.CREATE_NEW);
        var empty=Path.of("empty");
        var replacement=empty.resolve("data/demo/tags/items/test.json");
        Files.createDirectories(replacement.getParent());
        Files.writeString(replacement,"{\"replace\":true,\"values\":[]}", StandardOpenOption.CREATE_NEW);
        for (int generation=0;generation<4;generation++) {
            reload(access,recipes,generation==1?pack:generation==3?empty:null);
            var result=RuntimeSearch.find(access,recipes,obj("kind","recipe","id","demo:iron_from_stone"));
            if(result.getAsJsonArray("rows").size()!=(generation==1?1:0)) throw new AssertionError(result);
            if (generation>0) {
                var members=RuntimeSearch.find(access,recipes,obj("kind","entry","registry","minecraft:item","tag","demo:test"));
                int size=members.getAsJsonArray("rows").size();
                var reverse=RuntimeSearch.find(access,recipes,obj("kind","tag","registry","minecraft:item",
                    "entry","minecraft:quartz","id","demo:test"));
                int have=reverse.getAsJsonArray("rows").size();
                output.printf("pass=%d testTagMembers=%d quartzReferencesTag=%d%n",generation,size,have);
                if (have!=(generation==1?1:0)) throw new AssertionError(reverse);
                // Vanilla keeps the old named list when a pack disappears without an explicit empty tag.
                boolean stale=generation==2 && size!=0;
                if (generation==1 && size!=2 || generation==3 && size!=0)throw new AssertionError(members);
                if (members.get("partial").getAsBoolean()!=stale||reverse.get("partial").getAsBoolean()!=stale)
                    throw new AssertionError(members+" / "+reverse);
                if(stale){
                    if(members.getAsJsonArray("conflicts").size()!=size||reverse.getAsJsonArray("conflicts").size()!=1)
                        throw new AssertionError(members+" / "+reverse);
                    output.println("Tag listing and holder disagree: "+reverse.get("conflicts"));
                }
            }
            output.printf("pass=%d registries=%d items=%d itemTags=%d recipeIds=%d testRecipe=%d%n",generation,
                access.m_206193_().count(),BuiltInRegistries.f_257033_.m_6566_().size(),
                BuiltInRegistries.f_257033_.m_203613_().count(),recipes.m_44073_().count(),
                result.getAsJsonArray("rows").size());
        }
        reload(access,recipes,pack);
        PluginSmoke.check(access,recipes);
        output.println("OK: project plugins, startup patch, live readers and atomic reload");
        inMemoryRecipes(access);
        checkInputs(access,recipes);
        checkMenuAndScreen();
        output.println("OK: shared item tags, refill receipts and filtered GUI references");
        checkCursor(access,recipes);
        checkStackDetails(access);
        checkOutcomes(access,recipes);
        output.println("OK: conditional trim, exact standard results and unknown subclass coverage");
        output.println("OK: shaped dimensions, empty slots, item SNBT and explicit omission");
        output.println("OK: stable pagination, rejected changed filters, deleted rows and same-ID replacements");
        output.println("OK: runtime-only recipe add/replace/remove, smithing roles, tags and unresolved ingredients");
        var trial=Candidates.json("dev.recipe",obj("id","demo:iron_from_stone","content",Files.readString(recipe)));
        if(!trial.getAsJsonArray("diagnostics").isEmpty())throw new AssertionError(trial);
        var singular=Candidates.json("dev.recipe",obj("id","demo:iron_from_stone","content",Files.readString(recipe),
            "path","data/demo/recipe/iron_from_stone.json"));
        if(!str(singular.getAsJsonArray("diagnostics").get(0).getAsJsonObject(),"code").equals("recipe_layout"))
            throw new AssertionError(singular);
        var bad=Candidates.json("dev.recipe",obj("id","demo:bad","content","{\"type\":\"demo:unknown\"}"));
        if(bad.getAsJsonArray("diagnostics").isEmpty())throw new AssertionError(bad);
        var commands=new com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack>();
        commands.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.<net.minecraft.commands.CommandSourceStack>literal("example")
            .executes(c->{throw new AssertionError("a command was executed");}));
        var fn=Candidates.function(commands,null,"example\nunknown\n# ignored\nexample");
        if(fn.getAsJsonArray("diagnostics").size()!=1||fn.getAsJsonArray("diagnostics").get(0)
            .getAsJsonObject().get("line").getAsInt()!=2)throw new AssertionError(fn);
        output.println("Candidate recipes and mcfunction parsing OK");
        var details=GameQueries.recipe(recipes,access,obj("id","demo:iron_from_stone"));
        output.println(details);
        var find=RuntimeSearch.find(access,recipes,obj("kind","recipe","type","minecraft:smelting",
            "serializer","minecraft:smelting","output","minecraft:iron_ingot","input","minecraft:stone"));
        if(find.getAsJsonArray("rows").size()!=1||GameQueries.flag(find,"partial")||
            !str(find.getAsJsonArray("rows").get(0).getAsJsonObject(),"relation").equals("single"))
            throw new AssertionError(find);
        var tagged=RuntimeSearch.find(access,recipes,obj("kind","recipe","input","#demo:test","id","minecraft:iron_block"));
        if(tagged.getAsJsonArray("rows").size()!=1)throw new AssertionError(tagged);
        var mismatch=RuntimeSearch.find(access,recipes,obj("kind","recipe","input","#demo:test","id","demo:iron_from_stone"));
        if(!mismatch.getAsJsonArray("rows").isEmpty())throw new AssertionError(mismatch);
        var wrong=RuntimeSearch.find(access,recipes,obj("kind","recipe","id","demo:iron_from_stone",
            "output","minecraft:gold_ingot"));
        if(!wrong.getAsJsonArray("rows").isEmpty()||GameQueries.flag(wrong,"partial"))
            throw new AssertionError(wrong);
        if (args.length==1 && args[0].equals("--data-only")){
            checkReaders(access,recipes);
            output.println("OK: primary-only, fluid-only, secondary and failing recipe readers");
            return;
        }
        Wire.listen(Path.of(args[0]),()->(op,a)->switch (op) {
            case "session.describe" -> obj("source","headless-vanilla","minecraft","1.20.1",
                "protocol",VERSION,"mode","test-runtime","operations",List.of("runtime.find","server.recipe",
                "dev.recipe","dev.tag","dev.pack","dev.function","events.mark","events.read"));
            case "runtime.find" -> {
                var r=RuntimeSearch.find(access,recipes,a);
                r.addProperty("source","headless-vanilla");
                yield r;
            }
            case "dev.tag","dev.recipe","dev.pack" -> Candidates.json(op,a);
            case "dev.function" -> Candidates.function(commands,null,str(a,"content"));
            case "server.recipe" -> GameQueries.recipe(recipes,access,a);
            default -> throw fail("unsupported");
        });
    }
}
