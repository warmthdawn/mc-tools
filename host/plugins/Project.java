package dev.mcbenchjs;

import java.io.*;
import java.lang.instrument.ClassFileTransformer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.ConcurrentSkipListMap;
import javax.script.*;
import org.openjdk.nashorn.api.scripting.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.util.CheckClassAdapter;

// Only JDK types cross the boundary into Forge. Nothing from the selected
// project is added to the application's class path or its mods directory.
public final class Project implements ClassFileTransformer {
    private static final int LIMIT=256*1024;
    private final Path root;
    private final NashornScriptEngineFactory factory=new NashornScriptEngineFactory();
    private final Map<String,String> initial=new TreeMap<>();
    private final Map<String,Patch> patches=new HashMap<>();
    private final Map<String,Object> reports=new ConcurrentSkipListMap<>();
    private volatile boolean restart;
    private record Patch(String file,ScriptEngine engine,JSObject fn){}

    public Project(Path root){
        this.root=root;
        try{initial.putAll(files(true));}
        catch(IOException e){error("startup",e);return;}
        initial.forEach((file,source)->{
            try{
                var js=engine(getClass().getClassLoader());
                var hooks=new Hooks();
                js.put(ScriptEngine.FILENAME,file);
                js.put("plugin",hooks);
                js.eval(source);
                if(hooks.targets.isEmpty())throw new IllegalArgumentException("Missing plugin.transform");
                for(var name:hooks.targets.keySet())
                    if(patches.containsKey(name))throw new IllegalArgumentException("Duplicate target "+name);
                hooks.targets.forEach((name,fn)->{
                    patches.put(name,new Patch(file,js,fn));
                    report(name,file,"pending",null);
                });
            }catch(Exception|LinkageError|StackOverflowError ex){error(file,ex);}
        });
    }

    public boolean hasTransforms(){return !patches.isEmpty();}
    public ScriptEngine engine(ClassLoader app){
        return factory.getScriptEngine(new String[]{"--language=es6","--no-syntax-extensions"},app);
    }

    private Map<String,String> files(boolean startup) throws IOException {
        var out=new TreeMap<String,String>();
        if(root.getParent()==null||Files.isSymbolicLink(root.getParent())||Files.isSymbolicLink(root))
            throw new IOException("Linked plugins directory");
        if(Files.notExists(root))return out;
        try(var list=Files.newDirectoryStream(root,"*.js")){
            for(Path path:list){
                String name=path.getFileName().toString();
                if(name.startsWith(".")||name.endsWith(".startup.js")!=startup)continue;
                if(out.size()>=32)throw new IOException("Too many plugin files (32 per phase)");
                if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))throw new IOException("Expected a regular file: "+name);
                try(var input=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)){
                    var bytes=input.readNBytes(LIMIT+1);
                    if(bytes.length>LIMIT)throw new IOException("Exceeds 256 KiB");
                    out.put(name,StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
                }catch(IOException e){throw new IOException(name+" "+e.getMessage(),e);}
            }
        }
        return out;
    }

    public Map<String,String> scripts() throws IOException {
        try{restart=!initial.equals(files(true));}
        catch(IOException e){restart=true;throw e;}
        return files(false);
    }
    public Map<String,Object> status(){
        return Map.of("directory",root.toString(),"startup",List.copyOf(reports.values()),"restartRequired",restart);
    }
    public static final class Hooks {
        private final Map<String,JSObject> targets=new TreeMap<>();
        public void transform(String name,JSObject handler){
            if(name==null||!name.matches("[a-zA-Z_$][a-zA-Z0-9_$]*(\\.[a-zA-Z_$][a-zA-Z0-9_$]*)+")
                ||name.length()>512||!handler.isFunction()||targets.size()>=16
                ||targets.putIfAbsent(name.replace('.','/'),handler)!=null)
                throw new IllegalArgumentException("Invalid or duplicate transform target "+name);
        }
    }
    private static String message(Throwable e){
        String text=e.toString();
        return text.substring(0,Math.min(text.length(),768));
    }
    private void error(String file,Throwable e){
        reports.put("!"+file,Map.of("file",file,"status","error","error",message(e)));
        System.err.println("[mcbench] "+file+" "+message(e));
    }
    private void report(String name,String file,String status,Throwable e){
        var row=new TreeMap<String,String>();
        row.put("file",file);
        row.put("target",name.replace('/','.'));
        row.put("status",status);
        if(e!=null){
            row.put("error",message(e));
            System.err.println("[mcbench] "+file+" "+name+" "+message(e));
        }
        reports.put(name,row);
    }

    // JVM definition comes after the loader's own transformations (including Mixin).
    // Only publish a complete result on explicit success. Never retransform live classes.
    @Override public byte[] transform(ClassLoader loader,String name,Class<?> old,ProtectionDomain domain,byte[] bytes){
        var patch=patches.get(name);
        if(patch==null||old!=null||loader==null)return null;
        try{
            var reader=new ClassReader(bytes);
            var node=new ClassNode();
            reader.accept(node,0);
            Object result;
            synchronized(patch.engine()){result=patch.fn().call(null,node);}
            if(Boolean.FALSE.equals(result)){report(name,patch.file(),"skipped",null);return null;}
            if(!Boolean.TRUE.equals(result)||!name.equals(node.name))
                throw new IllegalArgumentException("Expected true or false and an unchanged class name");
            var writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            byte[] updated=writer.toByteArray();
            // Basic data-flow checks catch broken stacks without resolving game classes
            // recursively in the middle of class definition.
            new ClassReader(updated).accept(new CheckClassAdapter(null,true),0);
            report(name,patch.file(),"applied",null);
            return updated;
        }catch(Exception|LinkageError|StackOverflowError e){
            report(name,patch.file(),"error",e);
            return null;
        }
    }
}
