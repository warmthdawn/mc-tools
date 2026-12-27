package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.serialization.JsonOps;
import net.minecraft.commands.functions.CommandFunction;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.metadata.pack.PackMetadataSection;
import net.minecraft.tags.TagFile;
import net.minecraft.world.item.crafting.Recipe;
import static dev.mcbench.Scripts.*;
import static dev.mcbench.Wire.*;

final class Candidates {
    static final List<String> SERVER=List.of("dev.function","dev.recipe","dev.tag","dev.pack");
    static JsonObject check(MinecraftServer server,String op,JsonObject a){
        String code=str(a,"content");
        if(code.length()>524288)throw fail("candidate_too_large");
        if(op.equals("dev.function")){
            var source=server.createCommandSourceStack().withSuppressedOutput().withPermission(server.getFunctionCompilationLevel());
            return function(server.getFunctions().getDispatcher(),source,code);
        }
        return json(op,a,server.registryAccess());
    }
    static JsonObject function(CommandDispatcher<CommandSourceStack> dispatcher,CommandSourceStack source,String code){
        var problems=new ArrayList<JsonObject>();
        int line=0;
        var id=ResourceLocation.fromNamespaceAndPath("mcbench","candidate");
        for(var value:code.split("\\R",-1)){
            if(++line>4096)throw fail("too_many_lines");
            if(value.isBlank()||value.stripLeading().startsWith("#"))continue;
            try{
                // fromLines only parses commands. It never calls the function manager's execution method.
                CommandFunction.fromLines(id,dispatcher,source,List.of(value));
            }catch(IllegalArgumentException ex){
                String msg=Objects.toString(ex.getMessage(),"").replaceFirst("^Whilst parsing command on line 1: ","");
                problems.add(problem("command_parse",msg,line,0));
                if(problems.size()>64)break;
            }
        }
        return checked("server.commandFunction","parse",problems,"no_execution","no_world_resolution");
    }
    static JsonObject json(String op,JsonObject a){return json(op,a,null);}
    static JsonObject json(String op,JsonObject a,net.minecraft.core.RegistryAccess access){
        var problems=new ArrayList<JsonObject>();
        try{
            var object=JsonParser.parseString(str(a,"content")).getAsJsonObject();
            switch(op){
                case "dev.recipe" -> {
                    var id=GameQueries.id(a,"id");
                    if(a.has("path")&&str(a,"path").endsWith("data/"+id.toString().replace(":","/recipes/")+".json"))
                        problems.add(problem("recipe_layout","Minecraft 1.21.1 loads data/<namespace>/recipe/.",0,0));
                    Recipe.CODEC.parse(access.createSerializationContext(JsonOps.INSTANCE),object).error()
                        .ifPresent(err->problems.add(problem("recipe_decode",err.message(),0,0)));
                }
                case "dev.tag" -> {
                    var decoded=TagFile.CODEC.parse(JsonOps.INSTANCE,object);
                    decoded.error().ifPresent(err->problems.add(problem("tag_decode",err.message(),0,0)));
                }
                case "dev.pack" -> PackMetadataSection.CODEC.parse(JsonOps.INSTANCE,object.getAsJsonObject("pack")).error()
                    .ifPresent(err->problems.add(problem("pack_decode",err.message(),0,0)));
                default -> throw fail("unsupported");
            }
        }catch(Fault e){throw e;}
        catch(RuntimeException e){problems.add(problem("json_decode",e.getMessage(),0,0));}
        return checked("minecraft."+op.substring(4),"decode",problems,"no_reload");
    }
}
