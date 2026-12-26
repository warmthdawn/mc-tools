package dev.mcbenchcrt;

import java.util.*;
import java.lang.reflect.Modifier;
import com.google.gson.JsonObject;
import com.blamejared.crafttweaker.api.CraftTweakerAPI;
import com.blamejared.crafttweaker.api.util.ParseUtil;
import org.openzen.zenscript.parser.expression.ParsedExpressionNull;
import com.blamejared.crafttweaker.api.zencode.*;
import org.openzen.zencode.java.*;
import org.openzen.zenscript.codemodel.context.CompilingPackage;
import org.openzen.zenscript.codemodel.definition.ZSPackage;
import org.openzen.zenscript.lexer.*;
import org.openzen.zenscript.parser.*;
import net.minecraftforge.fml.common.Mod;
import dev.mcbench.Scripts;
import dev.mcbench.Scripts.View;
import static dev.mcbench.Scripts.*;

@Mod("mcbench_crt")
public final class CrtAdapter implements Scripts.Adapter {
    public CrtAdapter(){Scripts.register("crt",this);}
    private static IScriptLoader loader(String stage){
        return CraftTweakerAPI.getRegistry().getAllLoaders().stream().filter(it->it.name().equals(stage))
            .findFirst().orElseThrow(()->error("unknown_script_loader"));
    }
    @Override public JsonObject check(String file,String text,String stage){
        var parsers=CraftTweakerAPI.getRegistry().getBracketHandlers(loader(stage),null);
        return parse(file,text,parsers);
    }
    public static JsonObject parse(String file,String text,Map<String,BracketExpressionParser> parsers){
        var problems=new ArrayList<JsonObject>();
        var module=new org.openzen.zenscript.codemodel.Module("mcbench");
        var pack=new CompilingPackage(ZSPackage.createRoot(),module);
        BracketExpressionParser brackets=(pos,tokens)->{
            var prefix=tokens.required(ZSTokenType.T_IDENTIFIER,"identifier expected").content;
            tokens.required(ZSTokenType.T_COLON,": expected");
            var parser=parsers.get(prefix.toLowerCase(Locale.ROOT));
            if(parser==null)throw new ParseException(pos,"Unknown bracket "+prefix);
            // Some handlers need an actual script run or server registry. Re-read
            // only this bracket with the engine's lexer, preserving later errors.
            tokens.pushMark();
            try{
                var expression=parser.parse(pos,tokens);
                tokens.popMark();
                return expression;
            }catch(ParseException invalid){
                tokens.popMark();
                throw invalid;
            }catch(RuntimeException|LinkageError error){
                tokens.reset();
                ParseUtil.readBracketContent(pos,tokens);
                var row=problem("bracket_unavailable","Bracket <"+prefix+":…> could not be checked ("+error+")",
                    pos.fromLine,pos.fromLineOffset+1);
                row.addProperty("severity","warning");
                row.addProperty("prefix",prefix);
                row.addProperty("kind",error.getClass().getSimpleName());
                problems.add(row);
                return new ParsedExpressionNull(pos);
            }
        };
        try{
            var parsed=ParsedFile.parse(pack,brackets,file,text);
            for(var err:parsed.getErrors())problems.add(diagnostic(err));
        }catch(ParseException e){problems.add(diagnostic(e));}
        if(problems.size()>64)problems.sort(Comparator.comparing(p->p.get("severity").getAsString()));
        return checked("crt.zenscript","parse",problems,"no_type_resolution","no_execution","no_preprocessors");
    }
    static JsonObject diagnostic(ParseException e){
        return problem("zenscript_parse",e.message,e.position.fromLine,e.position.fromLineOffset+1);
    }
    @Override public void query(String topic,View page){
        var registry=CraftTweakerAPI.getRegistry();
        if(topic.equals("loaders")){
            var names=registry.getAllLoaders().stream().map(IScriptLoader::name).sorted().toList();
            for(var id:names)if(!page.add(id,data()))break;
            return;
        }
        var stage=loader(page.arg("stage","crafttweaker"));
        if(topic.equals("brackets")){
            for(var id:new TreeSet<>(registry.getBracketHandlers(stage,null).keySet()))
                if(!page.add(id,data("prefix","<"+id+":")))break;
            return;
        }
        var classes=registry.getZenClassRegistry().getClassData(stage);
        if(topic.equals("members")){
            String of=page.arg("of","");
            var rows=new ArrayList<JsonObject>();
            var target=classes.classes().get(of);
            if(target==null)target=classes.globals().get(of);
            if(target!=null)members(rows,target,false);
            var extensions=classes.expansions().get(of);
            if(target==null&&extensions.isEmpty())throw error("unknown_script_symbol");
            for(var extension:extensions)members(rows,extension,true);
            page.methods(rows);
            return;
        }
        var types=topic.equals("globals")?classes.globals():classes.classes();
        for(var entry:new TreeMap<>(types).entrySet()){
            var id=entry.getKey();
            var row=data("java",entry.getValue().getName(),"membersOf",id);
            if(!page.add(id,row))break;
        }
    }
    private static void members(List<JsonObject> rows,Class<?> type,boolean expansion){
        for(var m:type.getMethods()){
            String name,kind;
            if(m.isAnnotationPresent(ZenCodeType.Method.class)){name=m.getAnnotation(ZenCodeType.Method.class).value();kind="method";}
            else if(m.isAnnotationPresent(ZenCodeType.Getter.class)){name=m.getAnnotation(ZenCodeType.Getter.class).value();kind="getter";}
            else if(m.isAnnotationPresent(ZenCodeType.Setter.class)){name=m.getAnnotation(ZenCodeType.Setter.class).value();kind="setter";}
            else if(m.isAnnotationPresent(ZenCodeGlobals.Global.class)){name=m.getAnnotation(ZenCodeGlobals.Global.class).value();kind="global";}
            else continue;
            boolean skip=expansion&&Modifier.isStatic(m.getModifiers())&&!m.isAnnotationPresent(ZenCodeType.StaticExpansionMethod.class);
            var row=Scripts.method(name.isEmpty()?m.getName():name,m,skip?1:0);
            row.addProperty("kind",kind);
            row.addProperty("expansion",expansion);
            rows.add(row);
        }
        for(var f:type.getFields()){
            var mark=f.getAnnotation(ZenCodeType.Field.class);
            var global=f.getAnnotation(ZenCodeGlobals.Global.class);
            if(mark==null&&global==null)continue;
            String name=mark!=null?mark.value():global.value();
            rows.add(data("id",name.isEmpty()?f.getName():name,"kind","field","type",f.getGenericType().getTypeName()));
        }
    }
}
