package dev.mcbenchcreate;

import com.google.gson.*;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.AllTags.AllItemTags;
import com.simibubi.create.CreateClient;
import com.simibubi.create.content.equipment.goggles.GogglesItem;
import com.simibubi.create.content.trains.TrainHUD;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.*;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.*;
import com.simibubi.create.foundation.blockEntity.behaviour.scrollValue.ScrollValueBehaviour;
import dev.mcbench.HudReaders;
import dev.mcbench.GameQueries;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.world.item.crafting.Recipe;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

// Recipe inspection works on either side. HUD classes are only loaded on the client.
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

    @Mod.EventBusSubscriber(modid="mcbench_create",value=Dist.CLIENT,bus=Mod.EventBusSubscriber.Bus.MOD)
    public static final class Client {
        @SubscribeEvent public static void setup(FMLClientSetupEvent event) {
            event.enqueueWork(Client::register);
        }
        static void register() {
            boolean reader=HudReaders.register(1,"mcbench_create:context",Client::read);
            boolean scroll=HudReaders.guard(1,"mcbench_create:scroll",(hit,hand)->eligible(hit,hand,"scroll"));
            boolean filter=HudReaders.guard(1,"mcbench_create:filter",(hit,hand)->eligible(hit,hand,"filter"));
            if (!reader || !scroll || !filter) System.err.println("[mcbench_create] registration conflict");
        }
        private static String shortText(String input) {
            return input.substring(0,Math.min(256,input.length()));
        }
        private static JsonObject read() {
            var mc=Minecraft.m_91087_();
            var user=mc.f_91074_;
            var handler=CreateClient.VALUE_SETTINGS_HANDLER;
            var data=new JsonObject();
            data.addProperty("wearingGoggles",GogglesItem.isWearingGoggles(user));
            data.addProperty("useDown",mc.f_91066_.f_92095_.m_90857_());
            data.addProperty("heldTicks",handler.interactHeldTicks);
            data.addProperty("hoverTicks",handler.hoverTicks);
            // This tip can linger briefly after changing targets. Never use it
            // alone as permission to click. Guards check the live hit instead.
            var tip=new JsonArray();
            if (handler.hoverTicks>0 && handler.lastHoverTip!=null)
                handler.lastHoverTip.stream().limit(8).forEach(c->tip.add(shortText(c.getString())));
            data.add("recentHint",tip);
            if (TrainHUD.promptKeepAlive>0 && TrainHUD.currentPrompt!=null)
                data.addProperty("recentTrainPrompt",shortText(TrainHUD.currentPrompt.getString()));
            if (mc.f_91077_ instanceof BlockHitResult hit && hit.m_6662_()==HitResult.Type.BLOCK)
                data.add("regions",regions(mc,hit,InteractionHand.MAIN_HAND));
            else data.add("regions",new JsonArray());
            return data;
        }
        private static boolean eligible(BlockHitResult hit,InteractionHand hand,String kind) {
            var mc=Minecraft.m_91087_();
            if (mc.f_91066_.f_92095_.m_90857_() || CreateClient.VALUE_SETTINGS_HANDLER.interactHeldTicks!=-1)
                return false;
            return unique(regions(mc,hit,hand),kind);
        }
        static boolean unique(JsonArray rows,String kind) {
            int matches=0;
            for (var item:rows) {
                var row=item.getAsJsonObject();
                String status=row.get("status").getAsString();
                if ("miss".equals(status) || "inactive".equals(status)) continue;
                if (!"candidate".equals(status) || !kind.equals(row.get("kind").getAsString())) return false;
                matches++;
            }
            return matches==1;
        }
        private static JsonArray regions(Minecraft mc,BlockHitResult hit,InteractionHand hand) {
            var rows=new JsonArray();
            var level=mc.f_91073_;
            var pos=hit.m_82425_();
            var chunk=level.m_7726_().m_7131_(pos.m_123341_()>>4,pos.m_123343_()>>4);
            if (chunk==null || !(chunk.m_62954_().get(pos) instanceof SmartBlockEntity be) || be.m_58901_()) return rows;
            var user=mc.f_91074_;
            var main=user.m_21205_();
            var held=hand==InteractionHand.MAIN_HAND?main:user.m_21206_();
            boolean allowed=ValueSettingsInputHandler.canInteract(user) && !AllBlocks.CLIPBOARD.isIn(main);
            for (var behaviour:be.getAllBehaviours()) {
                if (!(behaviour instanceof ValueSettingsBehaviour settings)) continue;
                var row=new JsonObject();
                rows.add(row);
                String kind=behaviour instanceof ScrollValueBehaviour?"scroll":
                    behaviour instanceof FilteringBehaviour?"filter":"unknown";
                row.addProperty("kind",kind);
                row.addProperty("status","unknown");
                if (rows.size()>16) break;
                // FromSide would mutate a transform held by Create. If it is
                // not already aligned, report uncertainty instead of forcing it.
                if ("unknown".equals(kind) || behaviour instanceof SidedFilteringBehaviour) continue;
                if (!settings.isActive()) {row.addProperty("status","inactive");continue;}
                var transform=settings.getSlotPositioning();
                if (transform==null) continue;
                if (transform instanceof ValueBoxTransform.Sided sided && sided.getSide()!=hit.m_82434_()) {
                    row.addProperty("status","side_unconfirmed");continue;
                }
                if (!transform.shouldRender(level,pos,be.m_58900_())) {
                    row.addProperty("status","inactive");continue;
                }
                var offset=transform.getLocalOffset(level,pos,be.m_58900_());
                if (offset!=null) {
                    var center=new JsonArray();
                    center.add(offset.f_82479_);center.add(offset.f_82480_);center.add(offset.f_82481_);
                    row.add("center",center);
                }
                if (behaviour instanceof ScrollValueBehaviour scroll) {
                    if (scroll.label!=null) row.addProperty("label",shortText(scroll.label.getString()));
                    row.addProperty("value",scroll.value);
                }
                boolean onRegion=settings.testHit(hit.m_82450_());
                row.addProperty("testHit",onRegion);
                row.addProperty("requiresWrench",settings.onlyVisibleWithWrench());
                row.addProperty("acceptsValueSettings",settings.acceptsValueSettings());
                if (!onRegion) row.addProperty("status","miss");
                else if (!allowed || settings.bypassesInput(main) || !settings.mayInteract(user) ||
                        (settings.onlyVisibleWithWrench() && !AllItemTags.WRENCH.matches(held)))
                    row.addProperty("status","blocked");
                else row.addProperty("status","candidate");
            }
            return rows;
        }
    }
}
