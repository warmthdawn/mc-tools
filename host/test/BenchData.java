package dev.mcbenchtest;

import cpw.mods.modlauncher.api.ServiceRunner;
import net.minecraftforge.fml.loading.targets.ForgeClientLaunchHandler;

// Test-only data generator. Uses the installed SRG class paths and never invokes the client or server main.
public final class BenchData extends ForgeClientLaunchHandler {
    @Override public String name(){return "mcbenchdata";}
    @Override public boolean isData(){return true;}
    @Override protected ServiceRunner makeService(String[] args,ModuleLayer layer){
        return ()->{
            try{
                dataService(args,layer);
                verify(layer);
            }catch(Throwable e){
                e.printStackTrace();
                System.exit(1);
            }
            // Mod-created worker pools may outlive the data run in this disposable test JVM.
            System.exit(0);
        };
    }
    private static void verify(ModuleLayer layer)throws Exception{
        var host=layer.findModule("mcbench").orElseThrow(()->new AssertionError("No Host module"));
        var loader=host.getClassLoader();
        Class.forName("dev.mcbench.Workbench",true,loader);
        var level=Class.forName("net.minecraft.server.level.ServerLevel",false,loader);
        boolean injected=java.util.Arrays.stream(level.getDeclaredMethods())
            .anyMatch(m->m.getName().contains("mcbench$levelTick"));
        if(!injected)throw new AssertionError("Level Mixin not applied");
        if(Boolean.getBoolean("mcbench.test.scripts")){
            var scripts=Class.forName("dev.mcbench.Scripts",true,loader);
            var ops=scripts.getDeclaredMethod("operations");
            ops.setAccessible(true);
            String names=ops.invoke(null).toString();
            if(!names.contains("kubejs.events")||!names.contains("crt.classes"))throw new AssertionError(names);
            var json=Class.forName("com.google.gson.JsonObject",true,loader);
            var call=scripts.getDeclaredMethod("dispatch",String.class,json);
            call.setAccessible(true);
            for(String[] task:new String[][]{
                    {"kubejs.events","membersOf","id","ServerEvents.recipes"},
                    {"kubejs.globals","Item","stage","startup","id","Item"},
                    {"kubejs.members","parameters","stage","startup","of","StartupEvents.registry","id","create"},
                    {"dev.kubejs","ServerEvents.recipes","content","ServerEvents.recipes(e => e.remove({id: 'demo:old'}))","path","case.js"},
                    {"crt.loaders","crafttweaker","id","crafttweaker"},
                    {"crt.brackets","<item:","id","item"},
                    {"dev.crt","\"diagnostics\":[]","content","val stone = <item:minecraft:stone>;","path","case.zs"}}){
                var params=json.getConstructor().newInstance();
                for(int i=2;i<task.length;i+=2)
                    json.getMethod("addProperty",String.class,String.class).invoke(params,task[i],task[i+1]);
                var result=call.invoke(null,task[0],params).toString();
                if(!result.contains(task[1]))throw new AssertionError(task[0]+" "+result);
                System.out.println("MCBENCH "+task[0]+" "+result.substring(0,Math.min(320,result.length())));
            }
        }
        System.out.println("MCBENCH-DATA-OK Host and ServerLevel hook are present");
    }
}
