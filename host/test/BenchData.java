package dev.mcbenchtest;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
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
        var markerRow=loader.loadClass("com.google.gson.JsonObject").getConstructor().newInstance();
        var observe=loader.loadClass("dev.mcbench.GameQueries").getDeclaredMethod("mixins",Class.class,markerRow.getClass());
        observe.setAccessible(true);
        observe.invoke(null,level,markerRow);
        if(!markerRow.toString().contains("dev.mcbench.mixin.LevelMixin"))throw new AssertionError(markerRow);
        System.out.println("MCBENCH runtime Mixin evidence "+markerRow);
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
            if(Boolean.getBoolean("mcbench.test.create")){
                var filter=json.getConstructor().newInstance();
                json.getMethod("addProperty",String.class,String.class).invoke(filter,"id","create:crushing");
                String schema=call.invoke(null,"kubejs.recipe",filter).toString();
                if(!schema.contains("\"mode\":\"json\"")||!schema.contains("\"kind\":\"json\""))
                    throw new AssertionError(schema);
                System.out.println("MCBENCH default JSON recipe "+schema);
            }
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
                    {"dev.crt","\"diagnostics\":[]","content","val stone = <item:minecraft:stone>;","path","case.zs"},
                    {"dev.crt","bracket_unavailable","content","val t = <tag:items:minecraft:planks>;","path","tag.zs"},
                    {"dev.crt","zenscript_parse","content","val t = <tag:items:minecraft:planks>; val bad = ;","path","bad.zs"}}){
                var params=json.getConstructor().newInstance();
                for(int i=2;i<task.length;i+=2)
                    json.getMethod("addProperty",String.class,String.class).invoke(params,task[i],task[i+1]);
                var result=call.invoke(null,task[0],params).toString();
                if(!result.contains(task[1]))throw new AssertionError(task[0]+" "+result);
                System.out.println("MCBENCH "+task[0]+" "+result.substring(0,Math.min(320,result.length())));
            }
            loader.loadClass("dev.mcbench.ScriptReload").getMethod("run",Object.class).invoke(null,instance);
        }
        if(Boolean.getBoolean("mcbench.test.viewers")){
            var names=loader.loadClass("dev.mcbench.RecipeViewers").getDeclaredMethod("names");
            names.setAccessible(true);
            var registered=names.invoke(null);
            if(!java.util.List.of("emi","jei").equals(registered))throw new AssertionError(registered);
            System.out.println("MCBENCH registered client readers "+registered);
        }
        Endpoint recipe=Boolean.getBoolean("mcbench.test.create")?verifyProcessing(loader):null;
        System.out.println("MCBENCH-DATA-OK Host and ServerLevel hook are present");
        int seconds=Integer.getInteger("mcbench.test.seconds",0);
        if(seconds>0)serve(loader,recipe,seconds);
    }

    private interface Endpoint {Object call(Object args)throws Exception;}

    private static Endpoint verifyProcessing(ClassLoader loader)throws Exception{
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
        var baseline=fromJson.invoke(null,id,parse.invoke(null,java.nio.file.Files.readString(Path.of("gravel.json"))));
        manager.getMethod("m_44024_",Iterable.class).invoke(recipes,java.util.List.of(baseline));
        var search=loader.loadClass("dev.mcbench.RuntimeSearch").getDeclaredMethod("find",access,manager,json);
        search.setAccessible(true);
        var demand=parse.invoke(null,"{\"kind\":\"recipe\",\"output\":\"minecraft:flint\",\"input\":\"minecraft:gravel\"}");
        var found=search.invoke(null,lookup,recipes,demand).toString();
        if(!found.contains("\"id\":\"create:crushing/gravel\"")||!found.contains("\"chance\":0.1"))
            throw new AssertionError(found);
        System.out.println("MCBENCH secondary output "+found);
        var fluidId=key.getMethod("m_135820_",String.class).invoke(null,"create:compacting/chocolate");
        var liquid=fromJson.invoke(null,fluidId,parse.invoke(null,java.nio.file.Files.readString(Path.of("chocolate.json"))));
        manager.getMethod("m_44024_",Iterable.class).invoke(recipes,java.util.List.of(baseline,liquid));
        var input=parse.invoke(null,"{\"kind\":\"recipe\",\"input\":\"fluid:create:chocolate\",\"output\":\"create:bar_of_chocolate\"}");
        var matched=search.invoke(null,lookup,recipes,input).toString();
        if(!matched.contains("\"id\":\"create:compacting/chocolate\"")||!matched.contains("\"amount\":250")||
            matched.contains("create:crushing/gravel")||matched.contains("\"partial\":true"))throw new AssertionError(matched);
        System.out.println("MCBENCH fluid input "+matched);
        var has=json.getMethod("has",String.class);
        return a->(boolean)has.invoke(a,"kind")?search.invoke(null,lookup,recipes,a):detail.invoke(null,recipes,lookup,a);
    }

    // The test launch service and the production Host occupy different module layers.
    // Allow only these read-only handlers and marshal every request back to the data thread.
    private static void serve(ClassLoader loader,Endpoint recipe,int seconds)throws Exception{
        var actions=new TreeMap<String,Endpoint>();
        var json=loader.loadClass("com.google.gson.JsonObject");
        var scripts=loader.loadClass("dev.mcbench.Scripts");
        var ops=scripts.getDeclaredMethod("operations");
        var script=scripts.getDeclaredMethod("dispatch",String.class,json);
        var describe=scripts.getDeclaredMethod("describe");
        describe.setAccessible(true);
        var recipeReaders=loader.loadClass("dev.mcbench.GameQueries").getDeclaredMethod("recipeSources");
        recipeReaders.setAccessible(true);
        var candidate=loader.loadClass("dev.mcbench.Candidates").getDeclaredMethod("json",String.class,json);
        var mods=loader.loadClass("dev.mcbench.GameQueries").getDeclaredMethod("mods",json,String.class);
        var wire=loader.loadClass("dev.mcbench.Wire");
        var session=loader.loadClass("dev.mcbench.Wire$Session");
        var listen=wire.getDeclaredMethod("listen",Path.class,Supplier.class);
        var obj=wire.getDeclaredMethod("obj",Object[].class);
        var fail=wire.getDeclaredMethod("fail",String.class);
        for(var method:List.of(ops,script,candidate,mods,listen,obj,fail))method.setAccessible(true);
        for(Object item:(List<?>)ops.invoke(null)){
            String op=item.toString();
            actions.put(op,a->script.invoke(null,op,a));
        }
        for(String op:List.of("dev.recipe","dev.tag","dev.pack"))
            actions.put(op,a->candidate.invoke(null,op,a));
        if(recipe!=null){
            actions.put("server.recipe",recipe);
            actions.put("runtime.find",recipe);
        }
        actions.put("server.mods",a->mods.invoke(null,a,"forge-test"));
        actions.put("session.describe",a->obj.invoke(null,(Object)new Object[]{
            "mode","test-forge-data","protocol",1,"minecraft","1.20.1","operations",actions.keySet(),
            "scripts",describe.invoke(null),"recipeReaders",recipeReaders.invoke(null),"hostReload",0}));
        var tasks=new ArrayBlockingQueue<FutureTask<Object>>(16);
        var handler=Proxy.newProxyInstance(loader,new Class<?>[]{session},(proxy,method,args)->{
            var endpoint=actions.get((String)args[0]);
            if(endpoint==null)throw (RuntimeException)fail.invoke(null,"unsupported");
            var task=new FutureTask<Object>(()->endpoint.call(args[1]));
            if(!tasks.offer(task))throw (RuntimeException)fail.invoke(null,"busy");
            try{return task.get(12,TimeUnit.SECONDS);}
            catch(ExecutionException e){
                if(e.getCause() instanceof InvocationTargetException error)throw error.getCause();
                throw e.getCause();
            }catch(TimeoutException e){task.cancel(false);throw (RuntimeException)fail.invoke(null,"thread_timeout");}
        });
        var socket=new FutureTask<Void>(()->{
            listen.invoke(null,Path.of("session").toAbsolutePath(),(Supplier<Object>)()->handler);
            return null;
        });
        var thread=new Thread(socket,"mcbench-data-listener");
        thread.setDaemon(true);
        thread.start();
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);
        try{
            while(System.nanoTime()<deadline){
                if(socket.isDone()){socket.get();break;}
                var task=tasks.poll(100,TimeUnit.MILLISECONDS);
                if(task!=null)task.run();
            }
        }finally{thread.interrupt();thread.join(2000);}
    }
}
