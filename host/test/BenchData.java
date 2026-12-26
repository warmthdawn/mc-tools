package dev.mcbenchtest;

import cpw.mods.modlauncher.api.ServiceRunner;
import net.minecraftforge.fml.loading.targets.ForgeClientLaunchHandler;

// Test-only data generator. Uses the installed SRG class paths and never invokes the client or server main.
public final class BenchData extends ForgeClientLaunchHandler {
    @Override public String name(){return "mcbenchdata";}
    @Override public boolean isData(){return true;}
    @Override protected ServiceRunner makeService(String[] args,ModuleLayer layer){
        return ()->{
            dataService(args,layer);
            var host=layer.findModule("mcbench").orElseThrow(()->new AssertionError("No Host module"));
            var loader=host.getClassLoader();
            Class.forName("dev.mcbench.Workbench",true,loader);
            var level=Class.forName("net.minecraft.server.level.ServerLevel",false,loader);
            boolean injected=java.util.Arrays.stream(level.getDeclaredMethods())
                .anyMatch(m->m.getName().contains("mcbench$levelTick"));
            if(!injected)throw new AssertionError("Level Mixin not applied");
            System.out.println("MCBENCH-DATA-OK Host and ServerLevel hook are present");
        };
    }
}
