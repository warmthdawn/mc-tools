package dev.mcbenchjs;

import java.lang.instrument.ClassFileTransformer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.ConcurrentSkipListMap;
import com.google.gson.*;
import dev.mcbenchbridge.NodeWorker;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.util.CheckClassAdapter;
import org.objectweb.asm.util.Printer;

/** Startup-only. Node receives a description of selected methods. ASM nodes,
 * JVM types, class loaders and the original bytes stay in this process. */
public final class Project implements ClassFileTransformer {
    private final Map<String,JsonObject> patches=new HashMap<>();
    private final Map<String,JsonObject> reports=new ConcurrentSkipListMap<>();
    private JsonArray skipped=new JsonArray();
    private String fingerprint="";
    private NodeWorker worker;
    private static final Gson JSON=new Gson();
    public Project(Path root){
        try{
            String inventory=new String(Base64.getDecoder().decode(System.getProperty("mcbench.startup")),StandardCharsets.UTF_8);
            worker=new NodeWorker(JsonParser.parseString(inventory).getAsJsonObject(),true);
            var data=worker.description;
            skipped=data.getAsJsonArray("skipped");
            fingerprint=text(data,"fingerprint");
            for(var entry:data.getAsJsonArray("declarations")){
                var spec=entry.getAsJsonObject();
                String name=text(spec,"id").replace('.','/');
                patches.put(name,spec);
                report(name,spec,"pending",null);
            }
            if(patches.isEmpty())worker.close();
        }catch(Exception|LinkageError e){
            if(worker!=null)worker.close();
            patches.clear();
            report("startup",null,"error",e);
        }
    }
    public boolean hasTransforms(){return !patches.isEmpty();}
    public String status(){
        var row=new JsonObject();
        row.addProperty("fingerprint",fingerprint);
        row.add("startup",JSON.toJsonTree(reports.values()));
        row.add("skipped",skipped);
        return row.toString();
    }
    private void report(String name,JsonObject spec,String status,Throwable e){
        var row=new JsonObject();
        row.addProperty("target",name.replace('/','.'));
        row.addProperty("file",spec==null?"startup":text(spec,"file"));
        row.addProperty("status",status);
        if(e!=null){
            String msg=e.toString();
            row.addProperty("error",msg.substring(0,Math.min(msg.length(),1024)));
            System.err.println("[mcbench] "+row);
        }
        reports.put(name,row);
    }
    private static String text(JsonObject o,String key){return o.get(key).getAsString();}
    private static int number(JsonObject o,String key){return o.get(key).getAsBigDecimal().intValueExact();}
    private static List<AbstractInsnNode> code(MethodNode method){
        return Arrays.stream(method.instructions.toArray()).filter(i->i.getOpcode()>=0).toList();
    }
    private static JsonObject describe(ClassNode node,Set<String> selected){
        var info=new JsonObject();
        info.addProperty("name",node.name);
        var methods=new JsonArray();
        for(var method:node.methods){
            var desc=new JsonObject();
            desc.addProperty("name",method.name);desc.addProperty("desc",method.desc);
            methods.add(desc);
            if(!selected.contains(method.name+method.desc))continue;
            var instructions=new JsonArray();
            desc.add("instructions",instructions);
            for(var insn:code(method)){
                var item=new JsonObject();
                item.addProperty("op",Printer.OPCODES[insn.getOpcode()]);
                if(insn instanceof FieldInsnNode field){
                    item.addProperty("owner",field.owner);item.addProperty("name",field.name);item.addProperty("desc",field.desc);
                }else if(insn instanceof MethodInsnNode call){
                    item.addProperty("owner",call.owner);item.addProperty("name",call.name);item.addProperty("desc",call.desc);
                }else if(insn instanceof VarInsnNode var)item.addProperty("index",var.var);
                else if(insn instanceof LdcInsnNode ldc){
                    item.addProperty("type",ldc.cst.getClass().getSimpleName());
                    item.addProperty("value",String.valueOf(ldc.cst));
                }
                instructions.add(item);
            }
        }
        info.add("methods",methods);
        return info;
    }
    private static AbstractInsnNode instruction(JsonObject add){
        int op=Arrays.asList(Printer.OPCODES).indexOf(text(add,"op"));
        return switch(op){
            case Opcodes.ALOAD,Opcodes.ILOAD,Opcodes.LLOAD,Opcodes.FLOAD,Opcodes.DLOAD ->
                new VarInsnNode(op,number(add,"index"));
            case Opcodes.INVOKEVIRTUAL,Opcodes.INVOKESTATIC,Opcodes.INVOKEINTERFACE ->
                new MethodInsnNode(op,text(add,"owner"),text(add,"name"),text(add,"desc"),op==Opcodes.INVOKEINTERFACE);
            case Opcodes.GETFIELD,Opcodes.GETSTATIC ->
                new FieldInsnNode(op,text(add,"owner"),text(add,"name"),text(add,"desc"));
            case Opcodes.DUP,Opcodes.POP,Opcodes.POP2,Opcodes.SWAP -> new InsnNode(op);
            default -> throw new IllegalArgumentException("Unsupported insertion opcode "+text(add,"op"));
        };
    }
    private static void edit(ClassNode node,Set<String> selected,JsonObject change){
        String key=text(change,"method");
        if(!selected.contains(key))throw new IllegalArgumentException("Undeclared method "+key);
        var methods=node.methods.stream().filter(m->key.equals(m.name+m.desc)).toList();
        if(methods.size()!=1)throw new IllegalArgumentException("Expected one method "+key);
        var method=methods.get(0);
        var target=code(method).get(number(change,"at"));
        if(change.has("constant")==change.has("after"))throw new IllegalArgumentException("Expected constant or after");
        if(change.has("constant")){
            if(!(target instanceof LdcInsnNode ldc))throw new IllegalArgumentException("Expected an LDC instruction");
            String value=text(change,"constant");
            if(ldc.cst instanceof String)ldc.cst=value;
            else if(ldc.cst instanceof Integer)ldc.cst=Integer.valueOf(value);
            else if(ldc.cst instanceof Long)ldc.cst=Long.valueOf(value);
            else if(ldc.cst instanceof Double)ldc.cst=Double.valueOf(value);
            else if(ldc.cst instanceof Float)ldc.cst=Float.valueOf(value);
            else throw new IllegalArgumentException("Unsupported constant");
        }else{
            var after=change.getAsJsonArray("after");
            if(after.size()<1||after.size()>64)throw new IllegalArgumentException("Invalid insertion");
            var list=new InsnList();
            for(var el:after)list.add(instruction(el.getAsJsonObject()));
            method.instructions.insert(target,list);
        }
    }
    @Override public byte[] transform(ClassLoader loader,String name,Class<?> old,ProtectionDomain domain,byte[] bytes){
        var spec=patches.get(name);
        if(spec==null||old!=null||loader==null)return null;
        try{
            var reader=new ClassReader(bytes);
            var node=new ClassNode();
            reader.accept(node,0);
            var selected=new HashSet<String>();
            for(var key:spec.getAsJsonArray("methods"))selected.add(key.getAsString());
            var change=worker.call(text(spec,"key"),describe(node,selected),null,true);
            if(change.isJsonNull()){report(name,spec,"skipped",null);return null;}
            edit(node,selected,change.getAsJsonObject());
            var writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            byte[] updated=writer.toByteArray();
            new ClassReader(updated).accept(new CheckClassAdapter(null,true),0);
            report(name,spec,"applied",null);
            return updated;
        }catch(Exception|LinkageError|StackOverflowError e){
            report(name,spec,"error",e);
            return null;
        }
    }
}
