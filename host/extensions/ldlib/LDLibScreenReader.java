package dev.mcbenchldlib;

import com.google.gson.*;
import com.lowdragmc.lowdraglib.gui.modular.ModularUIGuiContainer;
import com.lowdragmc.lowdraglib.gui.widget.*;
import com.lowdragmc.lowdraglib.side.fluid.FluidStack;
import dev.mcbench.ScreenReaders;
import java.util.*;
import java.util.stream.Collectors;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.registries.ForgeRegistries;

@Mod("mcbench_ldlib")
@Mod.EventBusSubscriber(modid="mcbench_ldlib",value=Dist.CLIENT,bus=Mod.EventBusSubscriber.Bus.MOD)
public final class LDLibScreenReader {
    @SubscribeEvent public static void setup(FMLClientSetupEvent event){
        ScreenReaders.register(1,"ldlib:screen",LDLibScreenReader::read);
    }
    // Read only the widget's already synchronized client copy. Never ask a
    // tooltip supplier to simulate a machine operation or run a server handler.
    private static Object field(Class<?> type,Object widget,String key){
        try{
            var field=type.getDeclaredField(key);
            if(field.trySetAccessible())return field.get(widget);
        }catch(ReflectiveOperationException|RuntimeException ignored){}
        return null;
    }
    private static void read(Screen screen,ScreenReaders.View view){
        if(!(screen instanceof ModularUIGuiContainer container))return;
        var ui=container.modularUI;
        var info=new JsonObject();
        info.addProperty("left",ui.getGuiLeft());info.addProperty("top",ui.getGuiTop());
        info.addProperty("width",ui.getWidth());info.addProperty("height",ui.getHeight());
        view.describe(info);
        int n=0;
        for(var w:ui.getFlatVisibleWidgetCollection()){
            if(++n>2048){view.truncate();break;}
            if(!w.isVisible())continue;
            try{describe(w,view);}catch(RuntimeException|LinkageError e){view.truncate();}
        }
    }
    private static void describe(Widget w,ScreenReaders.View view){
        var data=new JsonObject();
        String kind,label=w.getId();
        boolean active=w.isActive();
        for(var parent=w.getParent();parent!=null;parent=parent.getParent()){
            if(!parent.isVisible())return;
            active&=parent.isActive();
        }
        if(w instanceof SlotWidget slot){
            if(slot.isPlayerContainer||slot.isPlayerHotBar||slot.getHandler()==null)return;
            kind="slot";int index=slot.getHandler().f_40219_;
            data.addProperty("slot",index);data.addProperty("io",String.valueOf(slot.getIngredientIO()));
            label="slot "+index;
            active=false; // Use the revisioned mcplay slot operation.
        }else if(w instanceof TankWidget tank){
            kind="tank";
            data.addProperty("tank",tank.getTank());
            data.addProperty("io",String.valueOf(tank.getIngredientIO()));
            var fluid=field(TankWidget.class,tank,"lastFluidInTank");
            var capacity=field(TankWidget.class,tank,"lastTankCapacity");
            var transfer=tank.getFluidTank();
            if(transfer!=null&&tank.getTank()>=0&&tank.getTank()<transfer.getTanks()){
                if(fluid==null)fluid=transfer.getFluidInTank(tank.getTank());
                if(!(capacity instanceof Number v)||v.longValue()==0)capacity=transfer.getTankCapacity(tank.getTank());
            }
            if(capacity instanceof Number value)data.addProperty("capacity",value);
            if(fluid instanceof FluidStack stack){
                var id=stack.isEmpty()?null:ForgeRegistries.FLUIDS.getKey(stack.getFluid());
                data.addProperty("fluid",id==null?null:id.toString());data.addProperty("amount",stack.getAmount());
                if(id!=null)label=id.toString();
            }
            var fill=field(TankWidget.class,tank,"allowClickFilled");
            var drain=field(TankWidget.class,tank,"allowClickDrained");
            active&=Boolean.TRUE.equals(fill)||Boolean.TRUE.equals(drain);
        }else if(w instanceof ProgressWidget bar){
            kind="progress";active=false;
            double value=bar.getLastProgressValue();
            if(Double.isFinite(value))data.addProperty("value",value);
        }else if(w instanceof SwitchWidget toggle){
            kind="switch";data.addProperty("pressed",toggle.isPressed());
        }else if(w instanceof ButtonWidget){
            kind="button";
        }else if(w instanceof TextFieldWidget input){
            kind="field";label=input.getCurrentString();
        }else if(w instanceof LabelWidget){
            kind="label";active=false;
            if(field(LabelWidget.class,w,"component") instanceof Component c)label=c.getString();
            else if(field(LabelWidget.class,w,"lastTextValue") instanceof String text)label=text;
        }else if(w instanceof TextBoxWidget){
            kind="label";active=false;
            if(field(TextBoxWidget.class,w,"textLines") instanceof List<?> lines)
                label=lines.stream().limit(8).map(Object::toString).collect(Collectors.joining(" "));
        }else return;
        if(label==null||label.isBlank()){
            var hints=w.getTooltipTexts();
            if(hints!=null&&!hints.isEmpty())label=hints.get(0).getString();
            if(label==null||label.isBlank())label=w.getClass().getSimpleName();
        }
        if(kind.equals("label")&&I18n.m_118936_(label))label=I18n.m_118938_(label);
        view.add(kind,label,w.getPositionX(),w.getPositionY(),w.getSizeWidth(),w.getSizeHeight(),active,data);
    }
}
