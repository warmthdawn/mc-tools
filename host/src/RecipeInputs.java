package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import static dev.mcbench.Wire.*;

// Reads loaded ingredients, never a recipe file. A predicate is tested only on
// fresh item samples. Never call Recipe.matches, assemble or a random roll.
final class RecipeInputs {
    private static final int MAX_ITEMS=8192, MAX_SLOTS=128, MAX_DISPLAY=32;
    private static final String[] ROLES={"template","base","addition"};
    private final List<Item> targets=new ArrayList<>();
    private final Set<Item> targetSet=Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean truncated;
    private int samples,choicesRead;

    // Stop between recipes. The caller returns a cursor rather than treating
    // work deferred to a later server-thread task as an unknown ingredient.
    boolean pageFull(){return samples>=4096||choicesRead>=32768;}

    RecipeInputs(RegistryAccess access,String id,boolean tag){
        var items=access.m_175515_(Registries.f_256913_);
        var key=ResourceLocation.m_135820_(id);
        if(tag){
            var label=TagKey.m_203882_(Registries.f_256913_,key);
            var members=items.m_203431_(label).orElseThrow(()->fail("unknown_tag"));
            for(var holder:members){
                var item=holder.m_203334_();
                if(!holder.m_203656_(label)){truncated=true;continue;}
                if(targets.size()>=MAX_ITEMS){truncated=true;break;}
                targets.add(item);
            }
        }else{
            if(!items.m_7804_(key))throw fail("unknown_item");
            targets.add(items.m_7745_(key));
        }
        targetSet.addAll(targets);
    }

    private static boolean accepts(SmithingRecipe recipe,int slot,ItemStack stack){
        return switch(slot){
            case 0 -> recipe.m_266166_(stack);
            case 1 -> recipe.m_266343_(stack);
            case 2 -> recipe.m_266253_(stack);
            default -> throw new IllegalArgumentException();
        };
    }

    private static void hit(GameQueries.RecipeStacks stacks,JsonObject row,ItemStack stack,int slot,String source,String role){
        var match=stacks.read(stack);
        match.addProperty("slot",slot);
        match.addProperty("source",source);
        stacks.annotate(match,slot);
        if(role!=null)match.addProperty("role",role);
        row.add("matchedInput",match);
    }

    // Null means a definitive answer within the advertised view. The match
    // itself is attached to the row so callers can distinguish both outcomes.
    String search(Recipe<?> recipe,JsonObject row,GameQueries.RecipeStacks stacks,String requiredBase){
        String unknown=truncated?"incomplete_tag":null;
        if(recipe instanceof SmithingRecipe smith){
            for(var item:targets){
                samples++;
                var stack=new ItemStack(item);
                if(stack.m_41619_())continue;
                for(int slot=0;slot<ROLES.length;slot++){
                    try{
                        // A tag can include several distinct bases. Continue trying
                        // template and addition even if this base is incompatible.
                        if(slot==1&&requiredBase!=null&&!requiredBase.equals(str(GameQueries.stack(stack),"id")))continue;
                        if(accepts(smith,slot,stack)){
                            hit(stacks,row,stack,slot,"SmithingRecipe",ROLES[slot]);
                            return null;
                        }
                    }catch(RuntimeException|LinkageError ex){unknown="slot_predicate_error";}
                }
            }
            return unknown;
        }
        int slot=-1,seen=0,probes=0;
        for(var ingredient:stacks.ingredients(recipe)){
            if(++slot>=MAX_SLOTS)return "ingredient_limit";
            if(ingredient==Ingredient.f_43901_)continue;
            boolean probe=ingredient.getClass()!=Ingredient.class;
            try{
                var choices=ingredient.m_43908_();
                if(choices.length==0){
                    if(probe||!ingredient.m_43947_())unknown="opaque_ingredients";
                    probe=true;
                }
                for(var stack:choices){
                    choicesRead++;
                    if(++seen>MAX_ITEMS)return "ingredient_limit";
                    if(!stack.m_41619_()&&targetSet.contains(stack.m_41720_())){
                        hit(stacks,row,stack,slot,"Ingredient.getItems",null);
                        return null;
                    }
                }
            }catch(RuntimeException|LinkageError ex){unknown="ingredient_read_error";probe=true;}
            if(probe)for(var item:targets){
                samples++;
                if(++probes>MAX_ITEMS)return "ingredient_limit";
                try{
                    var sample=new ItemStack(item);
                    if(!sample.m_41619_()&&ingredient.test(sample)){
                        hit(stacks,row,sample,slot,"Ingredient.test",null);
                        return null;
                    }
                }catch(RuntimeException|LinkageError ex){unknown="slot_predicate_error";}
            }
        }
        return slot<0&&stacks.inputSource==null?"opaque_ingredients":unknown;
    }

    static boolean acceptsBase(RegistryAccess access,SmithingRecipe recipe,String id){
        var items=access.m_175515_(Registries.f_256913_);
        var key=ResourceLocation.m_135820_(id);
        if(!items.m_7804_(key))return false;
        var stack=new ItemStack(items.m_7745_(key));
        return !stack.m_41619_()&&accepts(recipe,1,stack);
    }

    static void describe(Recipe<?> recipe,RegistryAccess access,JsonObject row,JsonObject flags,GameQueries.RecipeStacks stacks){
        var inputs=new JsonArray();
        row.add("ingredients",inputs);
        if(recipe instanceof SmithingRecipe smith){
            row.addProperty("inputSource","SmithingRecipe");
            var choices=new JsonArray[]{new JsonArray(),new JsonArray(),new JsonArray()};
            var totals=new int[ROLES.length];
            int seen=0;
            boolean incomplete=false;
            for(var item:access.m_175515_(Registries.f_256913_)){
                if(++seen>MAX_ITEMS){incomplete=true;break;}
                ItemStack sample;
                try{sample=new ItemStack(item);}
                catch(RuntimeException|LinkageError ex){incomplete=true;continue;}
                if(sample.m_41619_())continue;
                for(int slot=0;slot<ROLES.length;slot++){
                    try{
                        if(!accepts(smith,slot,sample))continue;
                        if(++totals[slot]<=MAX_DISPLAY)choices[slot].add(stacks.read(sample));
                        else flags.addProperty("partial",true);
                    }catch(RuntimeException|LinkageError ex){incomplete=true;}
                }
            }
            if(incomplete)flags.addProperty("partial",true);
            for(int i=0;i<ROLES.length;i++)inputs.add(obj("role",ROLES[i],"choices",choices[i],
                "total",incomplete?null:totals[i]));
            return;
        }
        for(var ingredient:stacks.ingredients(recipe)){
            if(inputs.size()>=MAX_SLOTS){flags.addProperty("partial",true);break;}
            var slot=new JsonObject();
            stacks.annotate(slot,inputs.size());
            var options=new JsonArray();
            slot.add("choices",options);
            inputs.add(slot);
            if(ingredient==Ingredient.f_43901_)slot.addProperty("empty",true);
            try{
                var choices=ingredient.m_43908_();
                slot.addProperty("total",choices.length);
                if(choices.length==0&&ingredient!=Ingredient.f_43901_&&(ingredient.getClass()!=Ingredient.class||!ingredient.m_43947_())){
                    slot.addProperty("opaque",true);
                    flags.addProperty("partial",true);
                }
                for(var item:choices){
                    if(options.size()>=MAX_DISPLAY){flags.addProperty("partial",true);break;}
                    options.add(stacks.read(item));
                }
            }catch(RuntimeException|LinkageError ex){
                slot.addProperty("error",ex.getClass().getSimpleName());
                slot.add("total",JsonNull.INSTANCE);
                flags.addProperty("partial",true);
            }
        }
        row.addProperty("inputSource",stacks.inputSource!=null?stacks.inputSource:inputs.isEmpty()?"unavailable":"Recipe.getIngredients");
        if(inputs.isEmpty()&&stacks.inputSource==null)flags.addProperty("partial",true);
    }
}
