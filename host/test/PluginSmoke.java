package dev.mcbench;

import java.nio.file.*;
import java.util.*;
import com.google.gson.*;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.crafting.RecipeManager;
import static dev.mcbench.Wire.*;

// Real installed game classes and a real Node child. No Forge mod or scripting mod on this class path.
final class PluginSmoke {
    static final class Target {String value(){return "before";}}
    static final class Skipped {String value(){return "unchanged";}}
    static final class Broken {String value(){return "valid";}}
    private static JsonObject reload(Wire.Session session,boolean expected){
        var result=session.call("control.plugins",obj()).getAsJsonObject();
        if(result.get("completed").getAsBoolean()!=expected)throw new AssertionError(result);
        return result.getAsJsonObject("plugins");
    }
    private static JsonObject status(Wire.Session session){
        return session.call("session.describe",obj()).getAsJsonObject().getAsJsonObject("plugins");
    }
    static void check(RegistryAccess access,RecipeManager recipes) throws Exception {
        var path=Path.of(System.getProperty("mcbench.plugins"));
        var a=path.resolve("a.mjs");
        String header="""
            // mcbench {"id":"demo","api":1,"side":"both","targets":[{"minecraft":"1.20.1","loader":"forge","mods":{}}]}
            """;
        String other=header.replace("demo","other");
        String code=header+"""
            import {basename} from "node:path"
            export default plugin=>{
              plugin.screen("local:ui",{select:{}},()=>({data:{title:"sample"}}))
              plugin.hud("local:hud",{select:{}},()=>({version:1}))
              plugin.block("local:block",{select:{side:"$face"},sided:true})
              plugin.query("local:custom",{select:{text:"$string"},description:"test query"},
                (row,args)=>({text:basename(row.text)+args.suffix}))
              plugin.play("local:custom",{select:{name:"$class"},description:"test play"})
              plugin.recipe("local:source",{
                type:"net.minecraft.world.item.crafting.SmeltingRecipe", recipeId:"demo:iron_from_stone",
                select:{id:"$id",slots:{from:"m_7527_()",each:{
                  slot:"$ingredient",items:{from:"m_43908_()",each:{item:"$stack"}}
                }}}
              },({id,slots})=>({inputs:[{ingredient:slots[0].slot,attributes:{chance:2}}],
                outputs:[slots[0].items[0].item],fluids:[],fixture:1,id}))
            }
            """;
        var env=obj("loader","forge","minecraft","1.20.1","side","client","mods",obj());
        Files.writeString(a,code);
        Wire.Session base=(op,args)->obj("operations",List.of());
        String dir=System.clearProperty("mcbench.plugins");
        var disabled=ProjectPlugins.attach(base,env,()->null);
        if(status(disabled)!=null)throw new AssertionError("Unexpected opt-in");
        try{
            disabled.call("control.plugins",obj());
            throw new AssertionError("Unexpected reload");
        }catch(Wire.Fault expected){if(!"plugins_disabled".equals(expected.getMessage()))throw expected;}
        System.setProperty("mcbench.plugins",dir);
        var session=ProjectPlugins.attach(base,env,()->null);
        if(!new Target().value().equals("after")||!new Skipped().value().equals("unchanged")||
            !new Broken().value().equals("valid"))throw new AssertionError(status(session));
        var loaded=status(session);
        var states=new TreeMap<String,String>();
        for(var el:loaded.getAsJsonArray("startup")){
            var report=el.getAsJsonObject();
            states.put(str(report,"target"),str(report,"status"));
        }
        if(loaded.has("error")||loaded.getAsJsonObject("active").getAsJsonArray("a.mjs").size()!=6||
            !ScreenReaders.names().contains("local:ui")||!GameQueries.recipeSources().contains("local:source")||
            !states.equals(Map.of(Target.class.getName(),"applied",Skipped.class.getName(),"skipped",Broken.class.getName(),"error")))
            throw new AssertionError(loaded);
        var custom=ProjectPlugins.call("query","a/b",obj("id","local:custom","params",obj("suffix","!")));
        if(!"b!".equals(str(custom.getAsJsonObject("data"),"text")))throw new AssertionError(custom);
        var entry=BlockReaders.snapshot().get("local:block");
        if(!entry.sided()||!BlockReaders.read(entry,null,null).has("data")||!HudReaders.sample().has("local:hud"))
            throw new AssertionError(status(session));
        var query=obj("kind","recipe","id","demo:iron_from_stone","details",true,
            "input","minecraft:stone","output","minecraft:stone");
        var found=RuntimeSearch.find(access,recipes,query);
        if(found.getAsJsonArray("rows").size()!=1)throw new AssertionError(found+" "+status(session));
        var row=found.getAsJsonArray("rows").get(0).getAsJsonObject();
        if(!"local:source".equals(str(row,"inputSource"))||row.getAsJsonObject("extensions")
            .getAsJsonObject("local:source").get("fixture").getAsInt()!=1)throw new AssertionError(found);
        long old=Controls.changes.get();
        var mark=Events.live.call("events.mark",obj());
        var b=path.resolve("b.mjs");
        Files.writeString(a,code.replace("version:1","version:2"));
        Files.writeString(b,other+"let invalid = ;");
        var failed=reload(session,false);
        if(!"b.mjs".equals(str(failed.getAsJsonObject("error"),"file"))||Controls.changes.get()!=old||
            HudReaders.sample().getAsJsonObject("local:hud").getAsJsonObject("data").get("version").getAsInt()!=1)
            throw new AssertionError(failed);
        Files.writeString(b,other+"export default p=>p.hud('local:hud',{select:{}},()=>({}))");
        reload(session,false);
        Files.writeString(b,other+"export default p=>p.hud('local:fault',{select:{}},()=>{throw Error('callback failed')})");
        var updated=reload(session,true);
        if(Controls.changes.get()!=old+1||HudReaders.sample().getAsJsonObject("local:hud").getAsJsonObject("data")
            .get("version").getAsInt()!=2||!status(session).has("readerErrors"))throw new AssertionError(updated);
        var changes=Events.live.call("events.read",obj("kind","reload","side","host","after",mark.get("cursor"),
            "where",obj("scope","plugins"))).getAsJsonArray("rows");
        if(changes.size()!=3||!"reload.complete".equals(str(changes.get(2).getAsJsonObject(),"kind")))
            throw new AssertionError(changes);
        Files.writeString(b,other+"export default p=>p.query('local:invalid',{select:{bad:{format:'unknown'}},description:'test'})");
        var invalid=reload(session,false);
        if(!str(invalid.getAsJsonObject("error"),"message").contains("invalid format")||Controls.changes.get()!=old+1)
            throw new AssertionError(invalid);
        Files.writeString(b,other.replace("1.20.1","1.21.1")+"throw Error('wrong platform executed')");
        if(reload(session,true).getAsJsonArray("skipped").size()!=1)throw new AssertionError(status(session));
        Files.delete(path.resolve("test.startup.mjs"));
        Files.delete(a);
        Files.delete(b);
        var empty=reload(session,true);
        if(!empty.get("restartRequired").getAsBoolean()||!new Target().value().equals("after")||
            !GameQueries.recipeSources().isEmpty()||!ScreenReaders.names().isEmpty()||
            !BlockReaders.snapshot().isEmpty()||!HudReaders.sample().entrySet().isEmpty())throw new AssertionError(empty);
        try{
            session.call("control.plugins",obj("source","throw 1"));
            throw new AssertionError("Accepted a remote script");
        }catch(Wire.Fault expected){}
        // A shared directory may contain client readers even on a dedicated host.
        Files.writeString(a,code);
        env.addProperty("side","server");
        var server=ProjectPlugins.attach(base,env,()->null);
        var dedicated=status(server);
        if(dedicated.has("error")||!ScreenReaders.names().isEmpty()||!HudReaders.sample().entrySet().isEmpty()||
            !GameQueries.recipeSources().contains("local:source")||!BlockReaders.snapshot().containsKey("local:block"))
            throw new AssertionError(dedicated);
        Files.delete(a);
        Files.createSymbolicLink(a,path.resolve("missing.js"));
        if(!reload(server,false).has("error"))throw new AssertionError("Linked script accepted");
        Files.delete(a);
        for(var fixture:List.of(List.of("process.exit(7)","exited 7"),List.of("new Promise(()=>{})","timeout"))){
            Files.writeString(a,header+"export default p=>p.query('local:bad',{select:{},description:'test'},()=>"+fixture.get(0)+")");
            reload(server,true);
            try{
                ProjectPlugins.call("query","object",obj("id","local:bad"));
                throw new AssertionError("Expected failed worker");
            }catch(Wire.Fault expected){
                if(!"reader_error".equals(expected.getMessage()))throw expected;
            }
            var error=status(server).getAsJsonObject("readerErrors").getAsJsonObject("query local:bad");
            if(!str(error,"message").contains(fixture.get(1)))throw new AssertionError(error);
        }
        Files.writeString(a,code);
        reload(server,true);
        if(status(server).has("readerErrors")||
            !ProjectPlugins.call("query","ok",obj("id","local:custom","params",obj("suffix","!"))).has("data"))
            throw new AssertionError("Failed recovery");
        Files.delete(a);
        reload(server,true);
    }
}
