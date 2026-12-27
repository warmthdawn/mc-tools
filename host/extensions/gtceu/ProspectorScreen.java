package dev.mcbenchgtceu;

import com.google.gson.JsonObject;
import com.gregtechceu.gtceu.api.gui.misc.ProspectorMode;
import com.gregtechceu.gtceu.api.gui.texture.ProspectingTexture;
import com.gregtechceu.gtceu.api.gui.widget.ProspectingMapWidget;
import com.lowdragmc.lowdraglib.gui.modular.ModularUIGuiContainer;
import dev.mcbench.ScreenReaders;
import java.util.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

@Mod.EventBusSubscriber(modid="mcbench_gtceu",value=Dist.CLIENT,bus=Mod.EventBusSubscriber.Bus.MOD)
public final class ProspectorScreen {
    @SubscribeEvent public static void setup(FMLClientSetupEvent event){
        ScreenReaders.register(1,"gtceu:prospector",ProspectorScreen::read);
    }
    // Restrict this adapter to what has arrived at the client's map. No chunk
    // scans or inference of Y coordinates from a two-dimensional display.
    private static Object field(Class<?> owner,Object object,String name){
        try{
            var f=owner.getDeclaredField(name);
            if(f.trySetAccessible())return f.get(object);
        }catch(ReflectiveOperationException ignored){}
        throw new IllegalStateException(name);
    }
    private static final class Hit {
        final String label;
        int total,column,best,x,z,last=-1;
        Hit(String label){this.label=label;}
        void add(int x,int z,int width){
            total++;
            int cell=x*width+z;
            if(cell!=last){last=cell;column=0;}
            if(++column>best){this.x=x;this.z=z;best=column;}
        }
    }
    private static void read(Screen screen,ScreenReaders.View view){
        if(!(screen instanceof ModularUIGuiContainer container))return;
        for(var w:container.modularUI.getFlatVisibleWidgetCollection()){
            if(!(w instanceof ProspectingMapWidget map)||!w.isVisible())continue;
            var info=new JsonObject();
            var raw=field(ProspectingMapWidget.class,map,"texture");
            if(raw instanceof ProspectingTexture texture){
                var mode=(ProspectorMode<?>)field(ProspectingTexture.class,texture,"mode");
                info.addProperty("mode",mode.unlocalizedName);
                info.addProperty("selected",texture.getSelected());
                scan(map,texture,mode,info,view);
            }else info.addProperty("waiting",true);
            view.describe(info);
            return;
        }
    }
    private static <T> void scan(ProspectingMapWidget widget,ProspectingTexture texture,ProspectorMode<T> mode,
                                 JsonObject info,ScreenReaders.View view){
        int width=texture.getImageWidth(),height=texture.getImageHeight();
        int left=widget.getPositionX()+3,top=widget.getPositionY()+(widget.getSizeHeight()-height)/2-1;
        int cx=(int)field(ProspectingTexture.class,texture,"playerChunkX");
        int cz=(int)field(ProspectingTexture.class,texture,"playerChunkZ");
        int size=mode.cellSize;
        if(size<1||16%size!=0||texture.data.length!=width/16*size||width!=height){view.truncate();return;}
        int scale=16/size;
        info.addProperty("centerChunkX",cx);info.addProperty("centerChunkZ",cz);
        info.addProperty("cellSizeBlocks",scale);
        var hits=new TreeMap<String,Hit>();
        int budget=262144;
        cells:for(int x=0;x<texture.data.length;x++){
            var row=texture.data[x];
            for(int z=0;z<row.length;z++){
                if(--budget<0){view.truncate();break cells;}
                if(row[z]==null)continue;
                for(var raw:row[z]){
                    if(--budget<0){view.truncate();break cells;}
                    if(raw==null)continue;
                    var value=mode.getItemClass().cast(raw);
                    String id=mode.getUniqueID(value);
                    if(id==null||id.isBlank())continue;
                    if(hits.size()>=128&&!hits.containsKey(id)){view.truncate();continue;}
                    hits.computeIfAbsent(id,k->new Hit(I18n.m_118938_(mode.getDescriptionId(value)))).add(x,z,width);
                }
            }
        }
        info.addProperty("resources",hits.size());
        hits.forEach((id,hit)->{
            var data=new JsonObject();
            data.addProperty("id",id);
            data.addProperty("samples",hit.total);
            data.addProperty("peak",hit.best);
            data.addProperty("blockX",(cx-width/32)*16+hit.x*scale);
            data.addProperty("blockZ",(cz-height/32)*16+hit.z*scale);
            view.add("deposit",hit.label,left+hit.x*scale,top+hit.z*scale,scale,scale,false,data);
        });
    }
}
