package dev.mcbenchcreate;

import com.google.gson.*;
import dev.mcbench.GameQueries;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.world.item.crafting.Recipe;
import java.util.*;
import net.minecraftforge.fml.common.Mod;

@Mod("mcbench_create")
public final class CreateAdapter {
    public CreateAdapter(){GameQueries.registerRecipeReader("create",CreateAdapter::processing);}

    // Read the loaded outputs directly. Rolling them could consume randomness and hide rare drops.
    private static JsonObject processing(Recipe<?> raw,GameQueries.RecipeStacks stacks){
        if(!(raw instanceof ProcessingRecipe<?> recipe))return null;
        var out=new JsonObject();
        out.addProperty("source","create.processing");
        out.addProperty("duration",recipe.getProcessingDuration());
        out.addProperty("heat",recipe.getRequiredHeat().name());
        var items=new JsonArray();
        var fluids=new JsonArray();
        for(var output:recipe.getRollableResults()){
            if(items.size()>=128){out.addProperty("partial",true);break;}
            var row=stacks.read(output.getStack());
            var chance=output.getChance();
            if(!Float.isFinite(chance)){out.addProperty("partial",true);row.add("chance",JsonNull.INSTANCE);}
            else row.addProperty("chance",chance);
            items.add(row);
        }
        for(var fluid:recipe.getFluidResults()){
            if(fluids.size()>=128){out.addProperty("partial",true);break;}
            var row=new JsonObject();
            row.addProperty("id",Objects.requireNonNull(ForgeRegistries.FLUIDS.getKey(fluid.getFluid())).toString());
            row.addProperty("amount",fluid.getAmount());
            fluids.add(stacks.tag(row,fluid.getTag()));
        }
        var inputs=new JsonArray();
        out.add("fluidInputs",inputs);
        try{
            int slot=0;
            slots:for(var ingredient:recipe.getFluidIngredients()){
                if(slot>=128){out.addProperty("fluidInputsPartial",true);break;}
                var choices=ingredient.getMatchingFluidStacks();
                if(choices.isEmpty())out.addProperty("fluidInputsPartial",true);
                for(var fluid:choices){
                    if(inputs.size()>=128){out.addProperty("fluidInputsPartial",true);break slots;}
                    var row=new JsonObject();
                    row.addProperty("slot",slot);
                    row.addProperty("id",Objects.requireNonNull(ForgeRegistries.FLUIDS.getKey(fluid.getFluid())).toString());
                    row.addProperty("amount",ingredient.getRequiredAmount());
                    inputs.add(stacks.tag(row,fluid.getTag()));
                }
                slot++;
            }
        }catch(RuntimeException|LinkageError error){
            out.addProperty("fluidInputsPartial",true);
            out.addProperty("fluidInputError",error.getClass().getSimpleName());
        }
        out.add("outputs",items);
        out.add("fluids",fluids);
        return out;
    }
}
