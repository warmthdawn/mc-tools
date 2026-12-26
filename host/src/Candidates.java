package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.serialization.JsonOps;
import net.minecraft.commands.CommandFunction;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.metadata.pack.PackMetadataSectionSerializer;
import net.minecraft.tags.TagFile;
import net.minecraft.world.item.crafting.RecipeManager;
import static dev.mcbench.Scripts.*;
import static dev.mcbench.Wire.*;

final class Candidates {
    static final List<String> SERVER=List.of("dev.function","dev.recipe","dev.tag","dev.pack");
    static JsonObject check(MinecraftServer server,String op,JsonObject a){
        String code=str(a,"content");
        if(code.length()>524288)throw fail("candidate_too_large");
        if(op.equals("dev.function")){
            var source=server.m_129893_().m_81324_().m_81325_(server.m_7034_());
            return function(server.m_129890_().m_136127_(),source,code);
        }
        return json(op,a);
    }
    static JsonObject function(CommandDispatcher<CommandSourceStack> dispatcher,CommandSourceStack source,String code){
        var problems=new ArrayList<JsonObject>();
        int line=0;
        var id=new ResourceLocation("mcbench","candidate");
        for(var value:code.split("\\R",-1)){
            if(++line>4096)throw fail("too_many_lines");
            if(value.isBlank()||value.stripLeading().startsWith("#"))continue;
            try{
                // fromLines only parses commands. It never calls the function manager's execution method.
                CommandFunction.m_77984_(id,dispatcher,source,List.of(value));
            }catch(IllegalArgumentException ex){
                String msg=Objects.toString(ex.getMessage(),"").replaceFirst("^Whilst parsing command on line 1: ","");
                problems.add(problem("command_parse",msg,line,0));
                if(problems.size()>64)break;
            }
        }
        return checked("server.commandFunction","parse",problems,"no_execution","no_world_resolution");
    }
    static JsonObject json(String op,JsonObject a){
        var problems=new ArrayList<JsonObject>();
        try{
            var object=JsonParser.parseString(str(a,"content")).getAsJsonObject();
            switch(op){
                case "dev.recipe" -> {
                    var id=GameQueries.id(a,"id");
                    if(a.has("path")&&str(a,"path").endsWith("data/"+id.toString().replace(":","/recipe/")+".json"))
                        problems.add(problem("recipe_layout","Minecraft 1.20.1 loads data/<namespace>/recipes/.",0,0));
                    if(RecipeManager.m_44045_(id,object)==null)throw new IllegalArgumentException("Recipe not decoded");
                }
                case "dev.tag" -> {
                    var decoded=TagFile.f_215958_.parse(JsonOps.INSTANCE,object);
                    decoded.error().ifPresent(err->problems.add(problem("tag_decode",err.message(),0,0)));
                }
                case "dev.pack" -> new PackMetadataSectionSerializer().m_6322_(object.getAsJsonObject("pack"));
                default -> throw fail("unsupported");
            }
        }catch(Fault e){throw e;}
        catch(RuntimeException e){problems.add(problem("json_decode",e.getMessage(),0,0));}
        return checked("minecraft."+op.substring(4),"decode",problems,"no_reload");
    }
}
