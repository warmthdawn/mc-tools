package dev.mcbench;

import com.google.gson.*;
import java.lang.reflect.*;
import java.util.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import static dev.mcbench.Wire.*;

/** Resolve a fixed, local selector on the owning thread. No arbitrary object
 * graph, member name from an RPC argument or live Java reference crosses IPC. */
final class PluginSnapshot {
    private final Object face;
    private final GameQueries.RecipeStacks stacks;
    private final List<Ingredient> slots=new ArrayList<>();
    private int budget=4096,chars=131072;
    PluginSnapshot(Object face,GameQueries.RecipeStacks stacks){this.face=face;this.stacks=stacks;}
    static Class<?> type(String name){
        try{return Class.forName(name,false,PluginSnapshot.class.getClassLoader());}
        catch(ClassNotFoundException e){throw new IllegalArgumentException("Missing class "+name,e);}
    }
    private static IllegalArgumentException bad(String detail){return new IllegalArgumentException("Plugin select: "+detail);}
    private static void keys(JsonObject o,String... names){
        if(!Set.of(names).containsAll(o.keySet()))throw bad("unexpected keys "+o.keySet());
    }
    private static boolean identifier(String name){
        return !name.isEmpty()&&Character.isJavaIdentifierStart(name.codePointAt(0))
            &&name.codePoints().allMatch(Character::isJavaIdentifierPart);
    }
    private static void validatePath(String path){
        if(path.length()>1024)throw bad("path too long");
        if(path.isEmpty())return;
        for(String part:path.split("\\.",-1)){
            String name=part.endsWith("()")?part.substring(0,part.length()-2):part;
            if(!identifier(name))throw bad("invalid member "+part);
        }
    }
    static void validate(JsonObject fields,int depth){
        if(depth>8||fields.size()>128)throw bad("too many fields or nesting levels");
        for(var entry:fields.entrySet()){
            if(!entry.getKey().matches("[A-Za-z][A-Za-z0-9_]{0,63}"))throw bad("invalid key "+entry.getKey());
            var spec=entry.getValue();
            if(spec.isJsonPrimitive()&&spec.getAsJsonPrimitive().isString()){
                validatePath(spec.getAsString());
                continue;
            }
            if(!spec.isJsonObject())throw bad("expected a selector for "+entry.getKey());
            var rule=spec.getAsJsonObject();
            keys(rule,"from","type","each","select","format","call","constant","static","optional");
            if(rule.has("each")&&rule.has("select"))throw bad("choose each or select");
            GameQueries.flag(rule,"optional");
            if(rule.has("from"))validatePath(str(rule,"from"));
            if(rule.has("format")&&(rule.has("each")||rule.has("select")||
                !Set.of("string","class","stack","ingredient").contains(str(rule,"format"))))
                throw bad("invalid format for "+entry.getKey());
            if(rule.has("call")&&!identifier(str(rule,"call")))
                throw bad("call requires a method name");
            if(rule.has("constant")){
                String[] parts=str(rule,"constant").split("#",-1);
                if(parts.length!=2||!identifier(parts[1]))throw bad("expected Class#FIELD");
                type(parts[0]);
            }
            if(rule.has("each"))validate(rule.getAsJsonObject("each"),depth+1);
            if(rule.has("select"))validate(rule.getAsJsonObject("select"),depth+1);
            if(rule.has("type"))type(str(rule,"type"));
            if(rule.has("static"))type(str(rule,"static"));
            if(rule.has("constant")&&!rule.has("call"))throw bad("constant requires call");
        }
    }
    private static Object member(Object value,String part,Object arg) throws ReflectiveOperationException {
        if(value==null)return null;
        boolean stat=value instanceof Class<?>;
        Class<?> cls=stat?(Class<?>)value:value.getClass();
        if(part.endsWith("()")){
            String name=part.substring(0,part.length()-2);
            if(Set.of("getClass","wait","notify","notifyAll","finalize").contains(name))throw bad(name);
            Method method=null;
            if(arg==null)method=cls.getMethod(name);
            else for(var candidate:cls.getMethods()){
                if(!candidate.getName().equals(name)||candidate.getParameterCount()!=1||candidate.isBridge()||
                    !candidate.getParameterTypes()[0].isInstance(arg))continue;
                if(method!=null)throw bad("ambiguous "+part);
                method=candidate;
            }
            if(method==null||Modifier.isStatic(method.getModifiers())!=stat||method.getReturnType()==void.class)
                throw bad("expected a public value getter "+cls.getName()+"."+part);
            return method.invoke(stat?null:value,arg==null?new Object[0]:new Object[]{arg});
        }
        var field=cls.getField(part);
        if(Modifier.isStatic(field.getModifiers())!=stat)throw bad(part);
        return field.get(stat?null:value);
    }
    private Object path(Object value,String path) throws ReflectiveOperationException {
        if(path.isEmpty())return value;
        for(String step:path.split("\\.",-1)){
            if(--budget<0)throw bad("read limit");
            if(value==null)return null;
            value=member(value,step,null);
        }
        return value;
    }
    private JsonElement leaf(Object v,String format){
        if(v==null)return JsonNull.INSTANCE;
        if(format.equals("class"))return new JsonPrimitive(v.getClass().getName());
        if(format.equals("stack")&&v instanceof ItemStack item)
            return stacks==null?GameQueries.stack(item):stacks.read(item);
        if(format.equals("ingredient")&&v instanceof Ingredient input&&stacks!=null){
            if(slots.size()>=128)throw bad("too many ingredient references");
            slots.add(input);
            return new JsonPrimitive(slots.size()-1);
        }
        if(format.equals("string")||v instanceof CharSequence||v instanceof Enum<?>||v instanceof Character){
            String text=v.toString();
            if((chars-=text.length())<0)throw bad("text limit");
            return new JsonPrimitive(text);
        }
        if(!format.isEmpty())throw bad("unsupported "+format+" value "+v.getClass().getName());
        if(v instanceof Boolean b)return new JsonPrimitive(b);
        if(v instanceof Long l && (l>9007199254740991L||l< -9007199254740991L))return new JsonPrimitive(l.toString());
        if(v instanceof Number n&&Double.isFinite(n.doubleValue()))return new JsonPrimitive(n);
        throw bad("provide a nested select or format for "+v.getClass().getName());
    }
    private JsonElement field(Object root,JsonElement spec) throws ReflectiveOperationException {
        if(spec.isJsonPrimitive()){
            String name=spec.getAsString();
            return switch(name){
                case "$id" -> stacks==null?JsonNull.INSTANCE:JSON.toJsonTree(stacks.recipeId);
                case "$face" -> leaf(face,"string");
                case "$class","$stack","$ingredient","$string" -> leaf(root,name.substring(1));
                default -> leaf(path(root,name),"");
            };
        }
        var rule=spec.getAsJsonObject();
        Object value=rule.has("static")?type(str(rule,"static")):root;
        if(rule.has("from"))value=path(value,str(rule,"from"));
        if(value==null)return JsonNull.INSTANCE;
        if(rule.has("call")){
            Object arg=null;
            if(rule.has("constant")){
                String[] parts=str(rule,"constant").split("#",-1);
                if(parts.length!=2)throw bad("expected Class#FIELD");
                arg=Objects.requireNonNull(member(type(parts[0]),parts[1],null));
            }
            value=member(value,str(rule,"call")+"()",arg);
        }
        if(value==null)return JsonNull.INSTANCE;
        Class<?> filter=rule.has("type")?type(str(rule,"type")):null;
        if(rule.has("each")){
            var all=new JsonArray();
            if(value instanceof Iterable<?> items){
                for(Object item:items)append(all,item,filter,rule);
            }else if(value.getClass().isArray()){
                for(int i=0;i<Array.getLength(value);i++)append(all,Array.get(value,i),filter,rule);
            }else throw bad("expected iterable or array");
            return all;
        }
        if(filter!=null&&!filter.isInstance(value))return JsonNull.INSTANCE;
        if(rule.has("select"))return select(value,rule.getAsJsonObject("select"));
        return leaf(value,rule.has("format")?str(rule,"format"):"");
    }
    private void append(JsonArray all,Object item,Class<?> filter,JsonObject rule){
        if(--budget<0||all.size()>=512)throw bad("collection limit");
        if(filter==null||filter.isInstance(item))all.add(select(item,rule.getAsJsonObject("each")));
    }
    JsonObject select(Object root,JsonObject fields){
        var row=new JsonObject();
        for(var entry:fields.entrySet()){
            if(--budget<0)throw bad("field limit");
            var spec=entry.getValue();
            try{row.add(entry.getKey(),field(root,spec));}
            catch(ReflectiveOperationException|RuntimeException e){
                if(spec.isJsonObject()&&GameQueries.flag(spec.getAsJsonObject(),"optional")&&
                    (e instanceof NoSuchFieldException||e instanceof NoSuchMethodException)){
                    row.add(entry.getKey(),JsonNull.INSTANCE);
                }else throw bad(entry.getKey()+": "+(e instanceof InvocationTargetException?e.getCause():e));
            }
        }
        return row;
    }
    List<GameQueries.RecipeSlot> inputs(JsonObject row){
        if(row==null||!row.has("inputs"))return null;
        var values=row.remove("inputs").getAsJsonArray();
        if(values.size()>128)throw bad("max 128 inputs");
        var result=new ArrayList<GameQueries.RecipeSlot>();
        for(var el:values){
            var v=el.getAsJsonObject();
            int i=num(v.get("ingredient"));
            JsonObject attrs=v.getAsJsonObject("attributes");
            if(attrs!=null)BlockReaders.bounded(attrs);
            result.add(new GameQueries.RecipeSlot(slots.get(i),attrs));
        }
        return result;
    }
}
