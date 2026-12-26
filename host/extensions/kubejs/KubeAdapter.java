package dev.mcbenchkube;

import com.google.gson.JsonObject;
import java.lang.reflect.Modifier;
import java.util.*;
import dev.latvian.mods.kubejs.event.*;
import dev.latvian.mods.kubejs.recipe.*;
import dev.latvian.mods.kubejs.recipe.schema.*;
import dev.latvian.mods.kubejs.script.*;
import dev.latvian.mods.rhino.*;
import dev.mcbench.Scripts;
import dev.mcbench.Scripts.View;
import net.minecraftforge.fml.common.Mod;
import static dev.mcbench.Scripts.*;

@Mod("mcbench_kubejs")
public final class KubeAdapter implements Scripts.Adapter {
    public KubeAdapter(){Scripts.register("kubejs",this);}
    @Override public JsonObject check(String file,String text,String stage){
        // Use a fresh compiler context from the installed Rhino. No scripts or JS getters are executed.
        var problems=new ArrayList<JsonObject>();
        try{Context.enter().compileString(text,file,1,null);}
        catch(RhinoException e){problems.add(problem("rhino_compile",e.details(),e.lineNumber(),e.columnNumber()));}
        var report=checked("kubejs.rhino","compile",problems,"no_execution","no_dynamic_resolution");
        if(problems.isEmpty()){
            try{
                var refs=References.read(file,text,stage);
                if(refs.size()>64){
                    refs.remove(64);
                    report.addProperty("referencesTruncated",true);
                }
                report.add("references",refs);
            }
            catch(RuntimeException e){report.addProperty("referencesUnavailable",true);}
        }
        return report;
    }
    @Override public void query(String topic,View page){
        var stage=ScriptType.valueOf(page.arg("stage","server").toUpperCase(Locale.ROOT));
        switch(topic){
            case "events" -> events(stage,page);
            case "recipe" -> {
                if(stage!=ScriptType.SERVER)throw error("server_stage_required");
                recipes(page);
            }
            case "globals","scripts","members" -> {
                var manager=stage.manager.get();
                if(manager==null||manager.context==null||manager.topLevelScope==null)throw error("script_scope_unavailable");
                if(topic.equals("members"))members(manager,page);
                else if(topic.equals("globals"))globals(manager,page);
                else scripts(manager,page);
            }
            default -> throw error("unsupported");
        }
    }
    static void events(ScriptType stage,View page){
        var groups=new TreeMap<>(EventGroup.getGroups());
        for(var group:groups.values())for(var h:new TreeMap<>(group.getHandlers()).values()){
            if(!h.scriptTypePredicate.test(stage))continue;
            String id=group.name+"."+h.name;
            var row=data("extra",h.extra==null?"none":h.extra.required?"required":"optional");
            if(page.exact()&&page.matches(id)){
                try{
                    row.addProperty("callback",h.eventType.get().getName());
                    row.addProperty("hasResult",h.getHasResult());
                    row.addProperty("membersOf",id);
                    row.addProperty("form",id+"("+(h.extra!=null&&h.extra.required?"selector, ":"")+"event => { })");
                }catch(RuntimeException|LinkageError e){page.skipped();}
            }
            if(!page.add(id,row))return;
        }
    }
    static void scripts(ScriptManager manager,View page){
        for(var entry:new TreeMap<>(manager.packs).entrySet())for(var file:entry.getValue().scripts){
            if(!page.add(file.info.location,data("pack",entry.getKey(),"priority",file.info.getPriority())))return;
        }
    }
    static void globals(ScriptManager manager,View page){
        var names=new TreeSet<String>();
        for(var key:manager.topLevelScope.getAllIds(manager.context))if(key instanceof String id)names.add(id);
        for(var name:names){
            var row=data();
            if(page.exact()&&page.matches(name)){
                var binding=global(manager,name);
                if(binding!=null){
                    row.addProperty("type",binding.type().getName());
                    row.addProperty("static",binding.statics());
                    row.addProperty("membersOf",name);
                }
            }
            if(!page.add(name,row))return;
        }
    }
    record Root(Class<?> type,boolean statics){}
    // Restrict lookup to a named binding on the top-level scope. Do not accept arbitrary Java class names.
    static Root global(ScriptManager manager,String name){
        if(!(manager.topLevelScope instanceof ScriptableObject scope))return null;
        var getter=scope.getGetterOrSetter(name,0,false);
        if(getter!=null&&!Undefined.isUndefined(getter))return null;
        if(!scope.has(manager.context,name,scope))return null;
        Object value=scope.get(manager.context,name,scope);
        if(value instanceof NativeJavaClass c)return new Root(c.getClassObject(),true);
        if(value instanceof NativeJavaObject wrapper)value=wrapper.unwrap();
        if(value instanceof Class<?> c)return new Root(c,true);
        if(value==null||value==Scriptable.NOT_FOUND||Undefined.isUndefined(value))return null;
        return new Root(value.getClass(),false);
    }
    static Root event(ScriptManager manager,String id){
        int dot=id.indexOf('.');
        if(dot<0)return global(manager,id);
        var group=EventGroup.getGroups().get(id.substring(0,dot));
        if(group==null)return null;
        var h=group.getHandlers().get(id.substring(dot+1));
        if(h==null||!h.scriptTypePredicate.test(manager.scriptType))return null;
        return new Root(h.eventType.get(),false);
    }
    static void members(ScriptManager manager,View page){
        var path=page.arg("of","").split("/",-1);
        if(path.length>6)throw error("path_too_long");
        var root=event(manager,path[0]);
        if(root==null)throw error("unknown_script_symbol");
        inspect(page,manager.context,manager.topLevelScope,root.type(),root.statics(),path);
    }
    public static void inspect(View page,Context cx,Scriptable scope,Class<?> type,boolean statics,String[] path){
        Set<Root> types=Set.of(new Root(type,statics));
        var rows=new ArrayList<JsonObject>();
        for(int i=0;i<path.length;i++){
            var next=new LinkedHashSet<Root>();
            boolean last=i==path.length-1;
            for(Root target:types){
                if(target.type().isPrimitive()||target.type()==Object.class)continue;
                var table=JavaMembers.lookupClass(cx,scope,target.type(),null,false);
                for(var member:table.getAccessibleMethods(cx,false)){
                    var method=member.method;
                    if(member.hidden||method.getDeclaringClass()==Object.class||method.isBridge()||method.isSynthetic()
                        ||Modifier.isStatic(method.getModifiers())!=target.statics())continue;
                    String name=member.name==null||member.name.isEmpty()?method.getName():member.name;
                    if(!table.has(name,target.statics()))continue;
                    if(!last){
                        if(path[i+1].equals(name))next.add(new Root(method.getReturnType(),false));
                    }else{
                        var row=Scripts.method(name,method,0);
                        if(!method.getReturnType().isPrimitive())row.addProperty("membersOf",page.arg("of","")+"/"+name);
                        rows.add(row);
                    }
                }
                for(var member:table.getAccessibleFields(cx,false)){
                    var field=member.field;
                    if(Modifier.isStatic(field.getModifiers())!=target.statics()||field.isSynthetic())continue;
                    String name=member.name==null||member.name.isEmpty()?field.getName():member.name;
                    if(!table.has(name,target.statics()))continue;
                    if(!last){
                        if(path[i+1].equals(name))next.add(new Root(field.getType(),false));
                    }else rows.add(data("id",name,"kind","field","type",field.getGenericType().getTypeName(),
                        "membersOf",page.arg("of","")+"/"+name));
                }
            }
            if(!last&&next.isEmpty())throw error("unknown_script_symbol");
            if(next.size()>8)throw error("ambiguous_overload");
            types=next;
        }
        page.methods(rows);
    }
    static JsonObject key(RecipeKey<?> key){
        return data("name",key.name,"aliases",new TreeSet<>(key.names),"preferred",key.preferred,
            "role",key.component.role().name(),"component",key.component.componentType(),
            "type",key.component.componentClass().getTypeName(),"optional",key.optional(),
            "builder",!key.noBuilders,"excluded",key.excluded,"allowEmpty",key.allowEmpty);
    }
    static void recipes(View page){
        for(var namespace:new TreeMap<>(RecipeNamespace.getAll()).values()){
            for(var entry:new TreeMap<>(namespace).entrySet()){
                var type=entry.getValue();
                String id=type.id.toString();
                var row=data("call","event.recipes["+quote(namespace.name)+"]["+quote(entry.getKey())+"]");
                if(page.exact()&&page.matches(id)){
                    var schema=type.schema;
                    var overloads=new ArrayList<JsonObject>();
                    row.addProperty("mode",schema instanceof JsonRecipeSchema?"json":"schema");
                    var constructors=schema.constructors();
                    for(int arity:constructors.keySet().intStream().sorted().toArray()){
                        var names=Arrays.stream(constructors.get(arity).keys()).map(k->k.name).toList();
                        overloads.add(data("arity",arity,"parameters",names));
                    }
                    // RecipeTypeFunction accepts a single Map or JsonObject when no unary constructor exists.
                    if(!constructors.containsKey(1))
                        overloads.add(data("arity",1,"parameters",List.of("json"),"kind","json"));
                    row.addProperty("returns",schema.recipeType.getName());
                    row.add("fields",data("v",Arrays.stream(schema.keys).map(KubeAdapter::key).toList()).get("v"));
                    row.add("overloads",data("v",overloads).get("v"));
                }
                if(!page.add(id,row))return;
            }
        }
    }
    static String quote(String text){return new com.google.gson.JsonPrimitive(text).toString();}
}
