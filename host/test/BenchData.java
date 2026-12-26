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
                if(Boolean.getBoolean("mcbench.test.create"))loadRegistries(layer);
                else dataService(args,layer);
                verify(layer);
            }catch(Throwable e){
                e.printStackTrace();
                System.exit(1);
            }
            // Mod-created worker pools may outlive the data run in this disposable test JVM.
            System.exit(0);
        };
    }
    // Create bundles a data-generation-only Registrate provider for development mappings.
    // Only initialize runtime registries in production-mapped recipe tests.
    private static void loadRegistries(ModuleLayer layer)throws Exception{
        var loader=layer.findModule("mcbench").orElseThrow().getClassLoader();
        loader.loadClass("net.minecraft.SharedConstants").getMethod("m_142977_").invoke(null);
        loader.loadClass("net.minecraft.server.Bootstrap").getMethod("m_135870_").invoke(null);
        var fml=loader.loadClass("net.minecraftforge.fml.ModLoader");
        var workers=loader.loadClass("net.minecraftforge.fml.ModWorkManager");
        var sync=workers.getMethod("syncExecutor").invoke(null);
        var parallel=workers.getMethod("parallelExecutor").invoke(null);
        fml.getMethod("gatherAndInitializeMods",loader.loadClass(workers.getName()+"$DrivenExecutor"),
                      java.util.concurrent.Executor.class,Runnable.class)
            .invoke(fml.getMethod("get").invoke(null),sync,parallel,(Runnable)()->{});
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
            // Test-only server script bindings with an empty pack list. No server process or world.
            var engine=loader.loadClass("dev.latvian.mods.kubejs.server.ServerScriptManager");
            var instance=engine.getConstructor(loader.loadClass("net.minecraft.server.MinecraftServer"))
                .newInstance(new Object[]{null});
            engine.getField("instance").set(null,instance);
            engine.getMethod("load").invoke(instance);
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
                    {"kubejs.members","parameters","of","ServerEvents.recipes","id","remove"},
                    {"kubejs.members","parameters","of","ServerEvents.recipes/custom","id","id"},
                    {"kubejs.members","\"suggestions\":[\"remove\"","of","ServerEvents.recipes","id","remvoe"},
                    {"kubejs.recipe","overloads","id","minecraft:smelting"},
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
        if(Boolean.getBoolean("mcbench.test.viewers")){
            var names=loader.loadClass("dev.mcbench.RecipeViewers").getDeclaredMethod("names");
            names.setAccessible(true);
            var registered=names.invoke(null);
            if(!java.util.List.of("emi","jei").equals(registered))throw new AssertionError(registered);
            System.out.println("MCBENCH registered client readers "+registered);
        }
        if(Boolean.getBoolean("mcbench.test.create"))verifyProcessing(loader);
        System.out.println("MCBENCH-DATA-OK Host and ServerLevel hook are present");
    }

    private static void verifyProcessing(ClassLoader loader)throws Exception{
        var manager=loader.loadClass("net.minecraft.world.item.crafting.RecipeManager");
        var access=loader.loadClass("net.minecraft.core.RegistryAccess");
        var key=loader.loadClass("net.minecraft.resources.ResourceLocation");
        var json=loader.loadClass("com.google.gson.JsonObject");
        var id=key.getMethod("m_135820_",String.class).invoke(null,"create:crushing/gravel");
        var parse=loader.loadClass("com.google.gson.JsonParser").getMethod("parseString",String.class);
        var fromJson=manager.getMethod("m_44045_",key,json);
        var recipes=manager.getConstructor().newInstance();
        var detail=loader.loadClass("dev.mcbench.GameQueries").getDeclaredMethod("recipe",manager,access,json);
        detail.setAccessible(true);
        var args=parse.invoke(null,"{\"id\":\"create:crushing/gravel\"}");
        var registry=loader.loadClass("net.minecraft.core.registries.BuiltInRegistries").getField("f_257047_").get(null);
        var lookup=access.getMethod("m_206165_",loader.loadClass("net.minecraft.core.Registry")).invoke(null,registry);
        for(var file:java.util.List.of("gravel.json","candidate.json")){
            var text=java.nio.file.Files.readString(java.nio.file.Path.of(file));
            var original=fromJson.invoke(null,id,parse.invoke(null,text));
            manager.getMethod("m_44024_",Iterable.class).invoke(recipes,java.util.List.of(original));
            var report=detail.invoke(null,recipes,lookup,args).toString();
            System.out.println("MCBENCH Create "+report);
        }
    }
}
