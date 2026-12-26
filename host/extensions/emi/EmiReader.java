package dev.mcbenchemi;

import dev.emi.emi.api.EmiApi;
import dev.emi.emi.api.recipe.EmiRecipeManager;
import dev.emi.emi.api.stack.EmiStack;
import dev.mcbench.RecipeViewers;
import dev.mcbench.RecipeViewers.Hit;
import net.minecraftforge.fml.common.Mod;

@Mod("mcbench_emi")
public final class EmiReader {
    public EmiReader() {
        if (!RecipeViewers.register("emi",()->open(EmiApi.getRecipeManager()),false))
            throw new IllegalStateException("duplicate EMI reader");
    }
    static RecipeViewers.Lookup open(EmiRecipeManager manager) {
        if (manager==null || manager.getCategories().isEmpty()) return null;
        return (key,input,category,hidden)->{
            var stack=key.fluid()==null ? EmiStack.of(key.item()) : EmiStack.of(key.fluid());
            var recipes=input?manager.getRecipesByInput(stack):manager.getRecipesByOutput(stack);
            return recipes.stream().map(r->{
                String group=r.getCategory().getId().toString();
                // EMI's use index also contains catalysts. Only accept ingredient slots here.
                boolean direct=(category==null || group.equals(category)) && (input
                    ? r.getInputs().stream().flatMap(i->i.getEmiStacks().stream()).anyMatch(s->s.isEqual(stack))
                    : r.getOutputs().stream().anyMatch(s->s.isEqual(stack)));
                return new Hit(group,r,direct,r::getId,r::getBackingRecipe);
            });
        };
    }
}
