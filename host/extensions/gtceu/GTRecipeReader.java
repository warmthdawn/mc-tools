package dev.mcbenchgtceu;

import com.google.gson.*;
import com.gregtechceu.gtceu.api.capability.recipe.*;
import com.gregtechceu.gtceu.api.recipe.GTRecipe;
import com.gregtechceu.gtceu.api.recipe.content.Content;
import com.gregtechceu.gtceu.api.recipe.ingredient.*;
import com.lowdragmc.lowdraglib.side.fluid.FluidStack;
import dev.mcbench.GameQueries;
import dev.mcbench.GameQueries.RecipeSlot;
import dev.mcbench.GameQueries.RecipeStacks;
import java.util.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

// Describe the loaded capability lists. Never invoke matching, random selection,
// recipe execution, or machine handlers. Choices within one slot are alternatives.
@Mod("mcbench_gtceu")
public final class GTRecipeReader {
    private static final int LIMIT=128;
    public GTRecipeReader(){
        GameQueries.registerRecipeReader("gtceu",GTRecipeReader::outcomes,GTRecipeReader::inputs);
    }
    private static JsonObject attributes(Content content,boolean tick){
        var data=new JsonObject();
        if(tick)data.addProperty("perTick",true);
        if(content.chance!=content.maxChance||content.tierChanceBoost!=0){
            data.addProperty("chance",content.chance);
            data.addProperty("maxChance",content.maxChance);
            data.addProperty("tierChanceBoost",content.tierChanceBoost);
        }
        return data;
    }
    private static RecipeSlot item(Content content,boolean tick){
        var data=attributes(content,tick);
        var raw=content.content;
        if(raw instanceof ItemStack stack){
            data.addProperty("count",stack.m_41613_());
            return new RecipeSlot(Ingredient.m_43927_(stack.m_41777_()),data);
        }
        if(!(raw instanceof Ingredient ingredient))throw new IllegalArgumentException("unknown item content");
        if(ingredient instanceof SizedIngredient sized){
            data.addProperty("count",sized.getAmount());
            if(sized.getInner() instanceof IntProviderIngredient)ingredient=sized.getInner();
        }
        if(ingredient instanceof IntProviderIngredient range){
            // Its representative stacks may sample a random amount.
            var provider=range.getCountProvider();
            data.remove("count");
            data.addProperty("minCount",provider.m_142739_());
            data.addProperty("maxCount",provider.m_142737_());
            ingredient=range.getInner();
        }
        return new RecipeSlot(ingredient,data);
    }
    private static List<RecipeSlot> inputs(Recipe<?> raw){
        if(!(raw instanceof GTRecipe recipe))return null;
        var result=new ArrayList<RecipeSlot>();
        for(boolean tick:new boolean[]{false,true}){
            var entries=tick?recipe.getTickInputContents(ItemRecipeCapability.CAP):recipe.getInputContents(ItemRecipeCapability.CAP);
            for(var entry:entries){
                if(result.size()>LIMIT)return result;
                var slot=item(entry,tick);
                if(entry.chance==0)slot.attributes().addProperty("consumed",false);
                result.add(slot);
            }
        }
        return result;
    }
    private static JsonObject outcomes(Recipe<?> raw,RecipeStacks stacks){
        if(!(raw instanceof GTRecipe recipe))return null;
        var out=new JsonObject();
        out.addProperty("duration",recipe.duration);
        out.addProperty("conditions",recipe.conditions.size());
        energy(out,"euPerTick",recipe.getTickInputContents(EURecipeCapability.CAP));
        energy(out,"generatedEuPerTick",recipe.getTickOutputContents(EURecipeCapability.CAP));
        var items=new JsonArray();
        out.add("outputs",items);
        int index=0;
        outputs:for(boolean tick:new boolean[]{false,true}){
            var entries=tick?recipe.getTickOutputContents(ItemRecipeCapability.CAP):recipe.getOutputContents(ItemRecipeCapability.CAP);
            for(var entry:entries){
                if(index>=LIMIT){out.addProperty("partial",true);break outputs;}
                try{
                    var slot=item(entry,tick);
                    var choices=slot.ingredient().m_43908_();
                    if(choices.length==0)out.addProperty("partial",true);
                    for(var choice:choices){
                        if(items.size()>=LIMIT){out.addProperty("partial",true);break outputs;}
                        var row=stacks.read(choice);
                        row.addProperty("slot",index);
                        if(choices.length>1)row.addProperty("alternatives",choices.length);
                        for(var e:slot.attributes().entrySet())row.add(e.getKey(),e.getValue());
                        if(row.has("minCount"))row.remove("count");
                        items.add(row);
                    }
                }catch(RuntimeException|LinkageError e){out.addProperty("partial",true);}
                index++;
            }
        }
        fluids(recipe,true,out,stacks);
        fluids(recipe,false,out,stacks);
        return out;
    }
    private static void energy(JsonObject out,String key,List<Content> entries){
        if(entries.isEmpty())return;
        long total=0;
        try{
            for(var entry:entries)total=Math.addExact(total,((Number)entry.content).longValue());
            out.addProperty(key,total);
        }catch(RuntimeException e){out.addProperty("partial",true);}
    }
    private static void fluids(GTRecipe recipe,boolean input,JsonObject out,RecipeStacks stacks){
        var list=new JsonArray();
        out.add(input?"fluidInputs":"fluids",list);
        String incomplete=input?"fluidInputsPartial":"partial";
        int index=0;
        for(boolean tick:new boolean[]{false,true}){
            var cap=FluidRecipeCapability.CAP;
            var entries=input?(tick?recipe.getTickInputContents(cap):recipe.getInputContents(cap))
                :(tick?recipe.getTickOutputContents(cap):recipe.getOutputContents(cap));
            for(var entry:entries){
                if(index>=LIMIT){out.addProperty(incomplete,true);return;}
                try{
                    var choices=entry.content instanceof FluidStack fluid?new FluidStack[]{fluid}:
                        ((FluidIngredient)entry.content).getStacks();
                    if(choices.length==0)out.addProperty(incomplete,true);
                    for(var choice:choices){
                        if(list.size()>=LIMIT){out.addProperty(incomplete,true);return;}
                        var id=ForgeRegistries.FLUIDS.getKey(choice.getFluid());
                        if(choice.isEmpty()||id==null){out.addProperty(incomplete,true);continue;}
                        var row=attributes(entry,tick);
                        row.addProperty("id",id.toString());
                        row.addProperty("amount",choice.getAmount());
                        row.addProperty("slot",index);
                        list.add(stacks.tag(row,choice.getTag()));
                    }
                }catch(RuntimeException|LinkageError e){out.addProperty(incomplete,true);}
                index++;
            }
        }
    }
}
