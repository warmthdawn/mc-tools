package dev.mcbench;

import java.nio.file.*;
import java.util.*;
import com.google.gson.*;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.crafting.RecipeManager;
import static dev.mcbench.Wire.*;

// Real installed game classes and the private engine. No Forge mod or scripting mod on this class path.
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
        var a=path.resolve("a.js");
        String code="""
            var Recipe = Java.type("net.minecraft.world.item.crafting.SmeltingRecipe");
            plugin.screen("local:ui", function(screen, view){ view.describe({title:"sample"}); });
            plugin.hud("local:hud", function(){ return {version:1}; });
            plugin.block("local:block", function(target, face){ return {side:String(face)}; }, true);
            plugin.recipe("local:source", Recipe.class.getName(), function(r, stack){
                if(String(r.m_6423_()) !== "demo:iron_from_stone") return null;
                var input = r.m_7527_().get(0);
                return {outputs:[stack(input.m_43908_()[0])], fluids:[], fixture:1};
            }, function(r){
                if(String(r.m_6423_()) !== "demo:iron_from_stone") return null;
                return [{ingredient:r.m_7527_().get(0),attributes:{chance:2}}];
            });
            """;
        Files.writeString(a,code);
        Wire.Session base=(op,args)->obj("operations",List.of());
        String dir=System.clearProperty("mcbench.plugins");
        var disabled=ProjectPlugins.attach(base,true);
        if(status(disabled)!=null)throw new AssertionError("Unexpected opt-in");
        try{
            disabled.call("control.plugins",obj());
            throw new AssertionError("Unexpected reload");
        }catch(Wire.Fault expected){if(!"plugins_disabled".equals(expected.getMessage()))throw expected;}
        System.setProperty("mcbench.plugins",dir);
        var session=ProjectPlugins.attach(base,true);
        if(!new Target().value().equals("after")||!new Skipped().value().equals("unchanged")||
            !new Broken().value().equals("valid"))throw new AssertionError(status(session));
        var loaded=status(session);
        var states=new TreeMap<String,String>();
        for(var el:loaded.getAsJsonArray("startup")){
            var report=el.getAsJsonObject();
            states.put(str(report,"target"),str(report,"status"));
        }
        if(loaded.has("error")||loaded.getAsJsonObject("active").getAsJsonArray("a.js").size()!=4||
            !ScreenReaders.names().contains("local:ui")||!GameQueries.recipeSources().contains("local:source")||
            !states.equals(Map.of(Target.class.getName(),"applied",Skipped.class.getName(),"skipped",Broken.class.getName(),"error")))
            throw new AssertionError(loaded);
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
        var b=path.resolve("b.js");
        Files.writeString(a,code.replace("version:1","version:2"));
        Files.writeString(b,"\nlet invalid = ;");
        var failed=reload(session,false);
        if(failed.getAsJsonObject("error").get("line").getAsInt()!=2||Controls.changes.get()!=old||
            HudReaders.sample().getAsJsonObject("local:hud").getAsJsonObject("data").get("version").getAsInt()!=1)
            throw new AssertionError(failed);
        Files.writeString(b,"plugin.hud('local:hud', function(){return {}})");
        reload(session,false);
        Files.writeString(b,"plugin.hud('local:fault', function(){throw Error('callback failed')})");
        var updated=reload(session,true);
        if(Controls.changes.get()!=old+1||HudReaders.sample().getAsJsonObject("local:hud").getAsJsonObject("data")
            .get("version").getAsInt()!=2||!status(session).has("readerErrors"))throw new AssertionError(updated);
        var changes=Events.live.call("events.read",obj("kind","reload","side","host","after",mark.get("cursor"),
            "where",obj("scope","plugins"))).getAsJsonArray("rows");
        if(changes.size()!=3||!"reload.complete".equals(str(changes.get(2).getAsJsonObject(),"kind")))
            throw new AssertionError(changes);
        Files.delete(path.resolve("test.startup.js"));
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
        var server=ProjectPlugins.attach(base,false);
        var dedicated=status(server);
        if(dedicated.has("error")||!ScreenReaders.names().isEmpty()||!HudReaders.sample().entrySet().isEmpty()||
            !GameQueries.recipeSources().contains("local:source")||!BlockReaders.snapshot().containsKey("local:block"))
            throw new AssertionError(dedicated);
        Files.delete(a);
        Files.createSymbolicLink(a,path.resolve("missing.js"));
        if(!reload(server,false).has("error"))throw new AssertionError("Linked script accepted");
        Files.delete(a);
        reload(server,true);
    }
}
