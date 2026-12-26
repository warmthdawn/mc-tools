import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import org.objectweb.asm.tree.*;
import com.google.gson.*;

/** A read-only view of selected outer classes and companions for Vineflower / javap. */
public final class Slice {
    record Request(String jar,String target,String pkg,String method,String mapping,String namespace,
                   String client,String directory,int limit,String marker) {}
    static final Set<String> seen = new HashSet<>();
    static final Map<String,List<String>> parents = new HashMap<>();
    static final Set<String> selections = new TreeSet<>();
    static int bytes,marked;

    static void hierarchy(ZipFile z, String owner) throws IOException{
        if(!seen.add(owner))return;
        ZipEntry e=z.getEntry(owner+".class");
        if(e==null)return;
        var reader=new ClassReader(Navigator.classBytes(z,e));
        parents.put(owner,Navigator.parents(reader));
        for(String p:parents.get(owner))hierarchy(z,p);
    }
    static String outer(String name){
        int i=name.indexOf('$');
        return i<0?name:name.substring(0,i);
    }
    static String className(String entry){
        return entry.substring(0,entry.length()-6);
    }
    static boolean valid(String entry){
        return entry.matches("[a-zA-Z0-9_$]+(?:/[a-zA-Z0-9_$]+)*");
    }
    static void prepare(Request r, ZipFile z) throws IOException {
        if(r.target!=null){
            if(z.getEntry(r.target+".class")==null)throw new IOException("class not found: "+r.target);
            selections.add(outer(r.target));
        }else{
            var all=z.entries();
            while(all.hasMoreElements()){
                String file=all.nextElement().getName();
                if(!file.endsWith(".class")||!file.startsWith(r.pkg+"/"))continue;
                String name=className(file);
                if(!valid(name) || name.lastIndexOf('/')!=r.pkg.length())continue;
                selections.add(outer(name));
                if(selections.size()>r.limit) throw new IOException("package has more than "+r.limit+" outer classes; narrow the scope or raise --limit");
            }
        }
        if(selections.isEmpty())throw new IOException("empty selection");
        for(String cls:selections){
            if(!valid(cls)||z.getEntry(cls+".class")==null)throw new IOException("invalid or missing outer class "+cls);
            if(r.mapping!=null)hierarchy(z,cls);
        }
        if(r.client!=null){
            try(var client=new ZipFile(r.client)){
                var pending=new ArrayList<String>();
                for(var ps:parents.values())pending.addAll(ps);
                seen.clear();
                for(String name:pending)if(!parents.containsKey(name))hierarchy(client,name);
            }
        }
    }
    static boolean methodMatches(String name,String desc,String query) {
        int i=query.indexOf('(');
        return i<0?query.equals(name):query.substring(0,i).equals(name) &&
            (desc.equals(query.substring(i))||query.endsWith(")") && desc.startsWith(query.substring(i)));
    }
    public static void main(String[] args) throws Exception {
        var gson=new Gson();
        Request r=gson.fromJson(new InputStreamReader(System.in,java.nio.charset.StandardCharsets.UTF_8),Request.class);
        var output=Path.of(r.directory);
        var files=new ArrayList<String>();
        var selected=new ArrayList<String>();
        String selectedTarget=null;
        try(var z=new ZipFile(r.jar)){
            prepare(r,z);
            Remapper mapper=r.mapping==null?null:Names.remapper(r.mapping,r.namespace,parents);
            var all=z.entries();
            while(all.hasMoreElements()){
                var e=all.nextElement();
                String file=e.getName();
                if(!file.endsWith(".class"))continue;
                String name=className(file);
                if(!selections.contains(outer(name)))continue;
                if(!valid(name)||files.size()>=512)throw new IOException("invalid or oversized selection");
                byte[] raw=Navigator.classBytes(z,e);
                if((bytes+=raw.length)>64*1024*1024)throw new IOException("selection larger than 64 MiB");
                var reader=new ClassReader(raw);
                if(!reader.getClassName().equals(name))throw new IOException("entry name and class name differ");
                String mapped=mapper==null?name:mapper.map(name);
                if(!valid(mapped))throw new IOException("invalid class path after mapping");
                if(name.equals(r.target))selectedTarget=mapped;
                if(mapper!=null || r.method!=null && name.equals(r.target)){
                    var node=new ClassNode();
                    reader.accept(node,0);
                    if(r.method!=null && name.equals(r.target)){
                        for(var m:node.methods){
                            String mn=mapper==null?m.name:mapper.mapMethodName(name,m.name,m.desc);
                            String md=mapper==null?m.desc:mapper.mapMethodDesc(m.desc);
                            if(!methodMatches(m.name,m.desc,r.method)&&!methodMatches(mn,md,r.method))continue;
                            selected.add(mn+md);
                            if(r.marker!=null){
                                m.visitAnnotation("Ldev/mctools/"+r.marker+";",false).visitEnd();
                                marked++;
                            }
                        }
                    }
                    var writer=new ClassWriter(0);
                    node.accept(mapper==null?writer:new ClassRemapper(writer,mapper));
                    raw=writer.toByteArray();
                }
                var target=output.resolve(mapped+".class");
                Files.createDirectories(target.getParent());
                Files.write(target,raw,StandardOpenOption.CREATE_NEW);
                files.add(mapped);
            }
        }
        if(r.method!=null && selected.isEmpty())throw new IOException("method/descriptor not found: "+r.method);
        var result=Navigator.object("selected",selected,"target",selectedTarget,"files",files,
                                    "outer",files.stream().map(Slice::outer).distinct().sorted().toList());
        System.out.println(gson.toJson(result));
    }
}
