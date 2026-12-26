package dev.mcbenchjei;

import dev.mcbench.RecipeViewers;
import dev.mcbench.RecipeViewers.Hit;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.forge.ForgeTypes;
import mezz.jei.api.recipe.*;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.common.Mod;

@Mod("mcbench_jei")
public final class JeiReader {
    public JeiReader() {
        if (!RecipeViewers.register("jei",Plugin::open,true)) throw new IllegalStateException("duplicate JEI reader");
    }
    @JeiPlugin
    public static final class Plugin implements IModPlugin {
        private static volatile IJeiRuntime runtime;
        @Override public ResourceLocation getPluginUid() {
            return Objects.requireNonNull(ResourceLocation.m_135820_("mcbench_jei:lookup"));
        }
        @Override public void onRuntimeAvailable(IJeiRuntime current) { runtime=current; }
        @Override public void onRuntimeUnavailable() { runtime=null; }
        static RecipeViewers.Lookup open() {
            IJeiRuntime active=runtime;
            if (active==null) return null;
            var manager=active.getRecipeManager();
            var factory=active.getJeiHelpers().getFocusFactory();
            return (key,input,category,hidden)->{
                var role=input?RecipeIngredientRole.INPUT:RecipeIngredientRole.OUTPUT;
                IFocus<?> focus=key.fluid()==null ? factory.createFocus(role,VanillaTypes.ITEM_STACK,key.item())
                    : factory.createFocus(role,ForgeTypes.FLUID_STACK,new FluidStack(key.fluid(),1000));
                var categories=manager.createRecipeCategoryLookup().limitFocus(List.of(focus));
                if (hidden) categories.includeHidden();
                return categories.get()
                    .filter(c->category==null || category.equals(c.getRecipeType().getUid().toString()))
                    .flatMap(c->recipes(manager,c,focus,hidden));
            };
        }
        private static <T> Stream<Hit> recipes(IRecipeManager manager,IRecipeCategory<T> c,IFocus<?> focus,boolean hidden) {
            var type=c.getRecipeType();
            var recipes=manager.createRecipeLookup(type).limitFocus(List.of(focus));
            if (hidden) recipes.includeHidden();
            return recipes.get().map(r->new Hit(type.getUid().toString(),r,true,
                ()->c.getRegistryName(r),()->r instanceof Recipe<?> actual?actual:null));
        }
    }
}
