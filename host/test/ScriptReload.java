package dev.mcbench;

import java.nio.file.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.Commands;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.ReloadableServerResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.*;
import net.minecraft.tags.TagManager;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.crafting.RecipeManager;
import static dev.mcbench.Wire.*;

// Loaded only into a disposable Host copy in the Forge integration test.
public final class ScriptReload {
    public static void run(Object engine)throws Exception{
        var folder=Files.createDirectories(Path.of("kubejs/server_scripts"));
        var script=folder.resolve("mcbench_test.js");
        var wrap=engine.getClass().getMethod("wrapResourceManager",CloseableResourceManager.class);
        var id="mcbench_test:from_script";
        var args=obj("kind","recipe","input","minecraft:blue_ice","output","minecraft:emerald","details",true);
        for(int width:new int[]{1,2,0}){
            var pattern=width==1?"['A','B']":"['AB']";
            String source=width==0?"":"""
                ServerEvents.recipes(event => {
                    event.shaped('2x minecraft:emerald', %s, {A:'minecraft:blue_ice',B:'minecraft:stick'}).id('%s')
                })
                """.formatted(pattern,id);
            Files.writeString(script,source);
            var packs=new MultiPackResourceManager(PackType.SERVER_DATA,List.of(new ServerPacksSource().m_246851_()));
            try(var data=(MultiPackResourceManager)wrap.invoke(engine,packs)){
                var layers=RegistryLayer.m_245849_();
                var dynamic=RegistryDataLoader.m_247207_(data,layers.m_247579_(),RegistryDataLoader.f_243803_);
                var access=layers.m_247705_(RegistryLayer.WORLDGEN,dynamic).m_247579_();
                var resources=new ReloadableServerResources(access,FeatureFlags.f_244332_,Commands.CommandSelection.DEDICATED,2);
                var listeners=resources.m_206890_().stream().filter(o->o instanceof TagManager||o instanceof RecipeManager).toList();
                SimpleReloadInstance.m_10815_(data,listeners,Runnable::run,Runnable::run,
                    CompletableFuture.completedFuture(net.minecraft.util.Unit.INSTANCE)).m_7237_().join();
                resources.m_206868_(access);
                var manager=resources.m_206887_();
                var request=args.deepCopy();
                int found=0;
                while(true){
                    var result=RuntimeSearch.find(access,manager,request);
                    for(var value:result.getAsJsonArray("rows")){
                        var row=value.getAsJsonObject();
                        if(!id.equals(str(row,"id")))continue;
                        found++;
                        if(num(row.get("width"))!=width||num(row.get("height"))!=3-width||
                            num(row.getAsJsonObject("result").get("count"))!=2)throw new AssertionError(row);
                    }
                    if(result.get("nextCursor").isJsonNull())break;
                    request.addProperty("cursor",str(result,"nextCursor"));
                }
                var exact=GameQueries.recipe(manager,access,obj("id",id));
                if(found!=(width==0?0:1)||exact.getAsJsonArray("rows").size()!=found)throw new AssertionError(exact);
                System.out.println("MCBENCH KubeJS reload width="+width+" matched="+found);
            }
        }
    }
}
