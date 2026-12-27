package dev.mcbench;

import java.nio.file.*;
import java.util.List;
import com.google.gson.*;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.data.event.GatherDataEvent;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import static dev.mcbench.Wire.*;

@EventBusSubscriber(modid="mcbench")
public final class NeoSmoke {
    static RecipeHolder<SmeltingRecipe> entry(ResourceLocation id,Item input,Item output){
        var stack=new ItemStack(output,2);
        stack.set(DataComponents.CUSTOM_NAME,Component.literal("bench-test"));
        return new RecipeHolder<>(id,new SmeltingRecipe("",CookingBookCategory.MISC,Ingredient.of(input),stack,1.5F,20));
    }
    static JsonObject find(RegistryAccess access,RecipeManager manager,String input,String output,int expected){
        var found=RuntimeSearch.find(access,manager,obj("kind","recipe","input","minecraft:"+input,
            "output","minecraft:"+output,"details",true));
        var rows=found.getAsJsonArray("rows");
        if(rows.size()!=expected||GameQueries.flag(found,"partial"))throw new AssertionError(found);
        return expected==0?found:rows.get(0).getAsJsonObject();
    }
    @SubscribeEvent public static void gather(GatherDataEvent event) throws Exception {
        if(!RegionClock.Access.class.isAssignableFrom(Level.class))throw new AssertionError("Missing level mixin");
        var access=RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        var recipes=new RecipeManager(access);
        var key=ResourceLocation.fromNamespaceAndPath("test","dynamic");
        var plugins=Files.createTempDirectory("neo-mcbench-");
        var module=plugins.resolve("experience.mjs");
        Files.writeString(module,"""
            // mcbench {"id":"test","api":1,"side":"both","targets":[{"minecraft":"1.21.1","loader":"neoforge","mods":{"neoforge":"21.1.251"}}]}
            import {basename} from 'node:path'
            export default p=>p.recipe('test:xp',{type:'net.minecraft.world.item.crafting.SmeltingRecipe',
              select:{xp:'getExperience()',name:'$id'}},({xp,name})=>({xp,text:basename(name)}))
            """);
        try {
            System.setProperty("mcbench.plugins",plugins.toString());
            var mods=new JsonObject();
            for(var mod:net.neoforged.fml.ModList.get().getMods())mods.addProperty(mod.getModId(),mod.getVersion().toString());
            var session=ProjectPlugins.attach((op,a)->obj("operations",List.of()),
                obj("loader",Platform.LOADER,"minecraft",Platform.MINECRAFT,"side","client","mods",mods),()->null);
            if(!GameQueries.recipeSources().contains("test:xp"))throw new AssertionError(session.call("session.describe",obj()));
            recipes.replaceRecipes(List.of(entry(key,Items.STONE,Items.IRON_INGOT)));
            var row=find(access,recipes,"stone","iron_ingot",1);
            var ext=row.getAsJsonObject("extensions").getAsJsonObject("test:xp");
            if(ext.get("xp").getAsFloat()!=1.5F||!key.toString().equals(str(ext,"text"))||
                !str(row.getAsJsonObject("result"),"snbt").contains("bench-test"))throw new AssertionError(row);
            recipes.replaceRecipes(List.of(entry(key,Items.DIRT,Items.GOLD_INGOT)));
            find(access,recipes,"stone","iron_ingot",0);
            find(access,recipes,"dirt","gold_ingot",1);
            recipes.replaceRecipes(List.of());
            find(access,recipes,"dirt","gold_ingot",0);
            var candidate=obj("id","test:dynamic","path","data/test/recipe/dynamic.json","content",
                """
                {"type":"minecraft:smelting","ingredient":{"item":"minecraft:stone"},"result":{"id":"minecraft:iron_ingot"}}
                """);
            var check=Candidates.json("dev.recipe",candidate,access);
            if(!check.getAsJsonArray("diagnostics").isEmpty())throw new AssertionError(check);
            candidate.addProperty("path","data/test/recipes/dynamic.json");
            if(Candidates.json("dev.recipe",candidate,access).getAsJsonArray("diagnostics").isEmpty())throw new AssertionError();
            System.out.println("MCBENCH_NEO_OK recipe add/replace/remove, component data, Node plugin, recipe codec, level mixin");
        }finally{
            ProjectPlugins.active.worker.close();
            Files.deleteIfExists(module);
            Files.deleteIfExists(plugins);
        }
    }
}
