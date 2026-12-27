import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import com.google.gson.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

/** Structural bytecode queries. None of the input archives are ever added to the classpath. */
public final class Navigator {
    record Request(String op,String query,String[] jars,String mapping,String namespace,
                   int offset,int limit,boolean nested,boolean inherited,Map<String,Set<String>> shadowed) {}
    final Request r;
    final Names.Query query;
    final List<Names.Row> aliases;
    final List<Names.Query> queries=new ArrayList<>();
    final List<Object> rows=new ArrayList<>();
    final List<String> issues=new ArrayList<>();
    final Map<String,List<String>> graph=new HashMap<>();
    final Map<String,List<String>> origins=new HashMap<>();
    final Set<String> nestedRead=new HashSet<>(), nestedSkipped=new HashSet<>();
    long nestedBudget=512L*1024*1024;
    int count,errors,scanned;
    boolean limited;
    static final int HEADER=ClassReader.SKIP_FRAMES|ClassReader.SKIP_CODE|ClassReader.SKIP_DEBUG;

    Navigator(Request req) throws IOException {
        r=req;
        query=Names.Query.parse(r.query);
        aliases=Names.lookup(r.mapping,query);
        if(aliases.isEmpty())queries.add(query);
        for(var a:aliases) {
            var k=a.in(r.namespace);
            queries.add(new Names.Query(k.owner(),k.name(),k.descriptor()));
        }
    }
    static Map<String,Object> object(Object... kv) {
        var row=new LinkedHashMap<String,Object>();
        for(int i=0;i<kv.length;i+=2) if(kv[i+1]!=null)row.put((String)kv[i],kv[i+1]);
        return row;
    }
    void problem(String path,Exception ex){
        errors++;
        if(issues.size()<12)issues.add(path+": "+ex.getClass().getSimpleName()+" "+ex.getMessage());
    }
    void add(Object row) {
        if(count++<r.offset)return;
        if(rows.size()>=r.limit){limited=true;return;}
        rows.add(row);
    }
    boolean owner(String name) {
        for(var q:queries) if(q.ownerMatches(name))return true;
        return false;
    }
    boolean matches(String owner,String name,String desc){
        for(var q:queries) {
            if(q.matches(new Names.Key(owner,name,desc)))return true;
            if(r.inherited && !q.name().isEmpty() && q.name().equals(name) && ancestor(owner,q)!=null &&
               q.matches(new Names.Key(q.owner(),name,desc)))return true;
        }
        return false;
    }
    static List<String> parents(ClassReader reader) {
        var result=new ArrayList<String>();
        if(reader.getSuperName()!=null)result.add(reader.getSuperName());
        Collections.addAll(result,reader.getInterfaces());
        return result;
    }
    String ancestor(String child,Names.Query target){
        var queue=new ArrayDeque<>(graph.getOrDefault(child,List.of()));
        var seen=new HashSet<String>();
        while(!queue.isEmpty()){
            var name=queue.removeFirst();
            if(!seen.add(name))continue;
            if(target.ownerMatches(name))return name;
            queue.addAll(graph.getOrDefault(name,List.of()));
        }
        return null;
    }
    String ancestor(String child){
        for(var q:queries){
            String found=ancestor(child,q);
            if(found!=null)return found;
        }
        return null;
    }
    static byte[] classBytes(ZipFile z, ZipEntry e) throws IOException {
        return bytes(z,e,16*1024*1024);
    }
    private static byte[] bytes(ZipFile z, ZipEntry e,int max) throws IOException {
        long n=e.getSize();
        if(n<0 || n>max)throw new IOException("oversized member");
        try(var in=z.getInputStream(e)){
            var data=in.readNBytes((int)n+1);
            var crc=new CRC32();crc.update(data);
            if(data.length!=n||crc.getValue()!=e.getCrc())throw new IOException("member size/CRC mismatch");
            return data;
        }
    }
    void scan(boolean hierarchy) {
        for(String jar:r.jars) {
            if(limited)break;
            scanJar(Path.of(jar),jar,0,hierarchy);
        }
    }

    void nested(ZipFile zip, ZipEntry entry, String path, int depth, boolean hierarchy) {
        if(!r.nested || depth>=3){nestedSkipped.add(path);return;}
        try {
            String name=entry.getName();
            if(name.startsWith("/") || name.contains("!/") || name.contains("\\") || name.contains("//")
                || Arrays.stream(name.split("/")).anyMatch(s->s.equals(".")||s.equals(".."))
                || name.chars().anyMatch(Character::isISOControl))throw new IOException("unaddressable JAR");
            if(nestedRead.add(path))nestedBudget-=entry.getSize();
            if(nestedRead.size()>2048||nestedBudget<0)throw new IOException("nested archive budget exceeded");
            var data=bytes(zip,entry,32*1024*1024);
            // Use a generated private name, never a member-provided filesystem path.
            Path temp=Files.createTempFile("mcjava-", ".jar");
            try {
                Files.write(temp,data);
                scanJar(temp,path,depth+1,hierarchy);
            } finally {Files.deleteIfExists(temp);}
        }catch(IOException|RuntimeException ex){problem(path,ex);}
    }

    void scanJar(Path file,String jar,int depth,boolean hierarchy) {
        boolean declaration=Set.of("class","members","annotations").contains(r.op);
        boolean refs=r.op.equals("refs")||r.op.equals("callers");
        String[] needles=queries.stream().map(q->q.name().isEmpty()?q.owner():q.name()).distinct().toArray(String[]::new);
        boolean prefilter=refs && !hierarchy && needles.length<20 &&
            Arrays.stream(needles).allMatch(n->n.chars().allMatch(i->i>0 && i<128));
        try(var z=new ZipFile(file.toFile())) {
            var entries=z.entries();
            Set<String> seen=new HashSet<>();
            var shadowed=r.shadowed==null ? Set.<String>of() : r.shadowed.getOrDefault(jar,Set.of());
            while(entries.hasMoreElements() && !limited) {
                var e=entries.nextElement();
                String name=e.getName();
                if(name.toLowerCase(Locale.ROOT).endsWith(".jar")){
                    String member=jar+"!/"+name;
                    if(!seen.add(name)){problem(member,new IOException("duplicate member"));continue;}
                    nested(z,e,member,depth,hierarchy);
                    continue;
                }
                if(!name.endsWith(".class")||name.startsWith("META-INF/")||name.equals("module-info.class"))continue;
                String cls=name.substring(0,name.length()-6),path=jar+"!/"+name;
                if(!seen.add(name)){problem(path,new IOException("duplicate member"));continue;}
                if(shadowed.contains(name))continue;
                if(!hierarchy && declaration && !owner(cls))continue;
                if(!hierarchy && r.op.equals("overrides") && ancestor(cls)==null)continue;
                try{
                    var data=classBytes(z,e);
                    if(!hierarchy)scanned++;
                    if(r.op.equals("mixins") && !new String(data,StandardCharsets.ISO_8859_1)
                            .contains("Lorg/spongepowered/asm/mixin/Mixin;"))continue;
                    if(prefilter) {
                        String raw=new String(data,StandardCharsets.ISO_8859_1);
                        boolean found=false;
                        for(String key:needles)if(raw.contains(key)){found=true;break;}
                        if(!found)continue;
                    }
                    var cr=new ClassReader(data);
                    if(!cr.getClassName().equals(cls))throw new IOException("class name mismatch");
                    if(hierarchy){
                        var ps=parents(cr);
                        List<String> existing=graph.putIfAbsent(cls,ps);
                        if(existing!=null && !existing.equals(ps))problem(path,new IOException("ambiguous hierarchy"));
                        origins.computeIfAbsent(cls,k->new ArrayList<>()).add(path);
                        continue;
                    }
                    if(r.op.equals("class")){
                        add(object("path",path,"kind","class","owner",cls,"access",cr.getAccess(),
                                   "super",cr.getSuperName(),"interfaces",cr.getInterfaces()));
                        continue;
                    }
                    var node=new ClassNode();
                    cr.accept(node,refs?ClassReader.SKIP_FRAMES:HEADER);
                    if(refs)references(node,path);
                    else declarations(node,path);
                }catch(IOException|RuntimeException ex){problem(path,ex);}
            }
        }catch(IOException|RuntimeException ex){problem(jar,ex);}
    }
    static List<AnnotationNode> all(List<AnnotationNode> a,List<AnnotationNode> b){
        var out=new ArrayList<AnnotationNode>();
        if(a!=null)out.addAll(a);
        if(b!=null)out.addAll(b);
        return out;
    }
    static Object value(Object v){
        if(v instanceof Type t)return t.getDescriptor();
        if(v instanceof AnnotationNode a)return annotation(a);
        if(v instanceof List<?> list)return list.stream().map(Navigator::value).toList();
        return v;
    }
    static Map<String,Object> annotation(AnnotationNode node){
        var result=object("descriptor",node.desc);
        var data=new LinkedHashMap<String,Object>();
        if(node.values!=null)for(int i=0;i<node.values.size();i+=2)data.put((String)node.values.get(i),value(node.values.get(i+1)));
        result.put("values",data);
        return result;
    }
    static boolean targetMatches(Names.Query q,Object value){
        if(value instanceof Type t && t.getSort()==Type.OBJECT)return q.ownerMatches(t.getInternalName());
        if(value instanceof String s)return q.ownerMatches(s.replace('.','/'));
        if(value instanceof List<?> xs)return xs.stream().anyMatch(o->targetMatches(q,o));
        return false;
    }
    void declarations(ClassNode c,String path) {
        if(r.op.equals("mixins")){
            for(var a:all(c.visibleAnnotations,c.invisibleAnnotations)){
                if(!a.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")||a.values==null)continue;
                for(int i=0;i<a.values.size();i+=2){
                    if(!Set.of("targets","value").contains(a.values.get(i)))continue;
                    Object v=a.values.get(i+1);
                    if(queries.stream().anyMatch(q->targetMatches(q,v))){
                        add(object("kind","mixin","owner",c.name,"path",path,"annotation",annotation(a)));
                        break;
                    }
                }
            }
            return;
        }
        if(r.op.equals("annotations") && query.name().isEmpty()){
            for(var a:all(c.visibleAnnotations,c.invisibleAnnotations))
                add(object("kind","class","path",path,"owner",c.name,"annotation",annotation(a)));
        }
        if(!r.op.equals("overrides"))for(var f:c.fields)
            member(c.name,"field",f.name,f.desc,f.signature,f.access,path,all(f.visibleAnnotations,f.invisibleAnnotations));
        for(var m:c.methods){
            if(r.op.equals("overrides") && ((m.access&(Opcodes.ACC_STATIC|Opcodes.ACC_PRIVATE))!=0 || m.name.startsWith("<")))continue;
            member(c.name,"method",m.name,m.desc,m.signature,m.access,path,all(m.visibleAnnotations,m.invisibleAnnotations));
        }
    }
    void member(String cls,String kind,String name,String desc,String signature,int access,String path,List<AnnotationNode> ann){
        String parent=r.op.equals("overrides")?ancestor(cls):null;
        if(!matches(parent==null?cls:parent,name,desc))return;
        var row=object("kind",kind,"path",path,"owner",cls,"name",name,"descriptor",desc,
                       "signature",signature,"access",access,"ancestor",parent,
                       "symbol",new Names.Key(cls,name,desc).toString());
        if(r.op.equals("annotations")){
            for(var a:ann){var item=new LinkedHashMap<>(row);item.put("annotation",annotation(a));add(item);}
        } else {
            if(!ann.isEmpty())row.put("annotations",ann.stream().map(a->a.desc).toList());
            add(row);
        }
    }
    void ref(String path,String caller,String kind,String cls,String name,String desc,int line,int opcode) {
        if(!matches(cls,name,desc))return;
        if(r.op.equals("callers") && !kind.equals("invoke") && !kind.equals("methodHandle"))return;
        add(object("path",path,"kind",kind,"caller",caller,"owner",cls,"name",name,"descriptor",desc,
                   "symbol",new Names.Key(cls,name,desc).toString(),"line",line>0?line:null,"opcode",opcode>=0?opcode:null));
    }
    void typeRef(String path,String caller,Type type,int line){
        if(type.getSort()==Type.ARRAY)type=type.getElementType();
        if(type.getSort()==Type.OBJECT)ref(path,caller,"type",type.getInternalName(),"","",line,-1);
        if(type.getSort()==Type.METHOD){
            typeRef(path,caller,type.getReturnType(),line);
            for(Type arg:type.getArgumentTypes())typeRef(path,caller,arg,line);
        }
    }
    void handle(String path,String caller,Object o,int line){
        if(o instanceof Handle h)ref(path,caller,h.getTag()<=4?"fieldHandle":"methodHandle",h.getOwner(),h.getName(),h.getDesc(),line,h.getTag());
        if(o instanceof Type t && query.name().isEmpty())typeRef(path,caller,t,line);
    }
    void references(ClassNode c,String path){
        boolean types=query.name().isEmpty();
        if(types){
            if(c.superName!=null)ref(path,c.name,"extends",c.superName,"","",0,-1);
            for(var i:c.interfaces)ref(path,c.name,"implements",i,"","",0,-1);
            for(var f:c.fields)typeRef(path,c.name+"#"+f.name,Type.getType(f.desc),0);
        }
        for(var m:c.methods){
            if(limited)return;
            int line=0;
            String caller=new Names.Key(c.name,m.name,m.desc).toString();
            if(types)typeRef(path,caller,Type.getMethodType(m.desc),0);
            for(var ins:m.instructions){
                if(limited)return;
                int op=ins.getOpcode();
                if(ins instanceof LineNumberNode ln)line=ln.line;
                else if(ins instanceof MethodInsnNode x)ref(path,caller,"invoke",x.owner,x.name,x.desc,line,op);
                else if(ins instanceof FieldInsnNode x)ref(path,caller,op==Opcodes.GETFIELD||op==Opcodes.GETSTATIC?"read":"write",x.owner,x.name,x.desc,line,op);
                else if(ins instanceof TypeInsnNode x && types)ref(path,caller,"type",x.desc,"","",line,op);
                else if(ins instanceof LdcInsnNode x)handle(path,caller,x.cst,line);
                else if(ins instanceof InvokeDynamicInsnNode x){
                    handle(path,caller,x.bsm,line);
                    for(var arg:x.bsmArgs)handle(path,caller,arg,line);
                }
            }
        }
    }
    Object run(){
        if(r.op.equals("map"))for(var alias:aliases)add(alias);
        else {
            if(r.inherited||Set.of("children","overrides","parents").contains(r.op))scan(true);
            if(r.op.equals("parents")){
                for(String start:new TreeSet<>(graph.keySet())){
                    if(!owner(start))continue;
                    var pending=new ArrayDeque<String>();
                    pending.add(start);
                    var seen=new HashSet<String>();
                    seen.add(start);
                    while(!pending.isEmpty()&&!limited){
                        String from=pending.remove();
                        for(String type:graph.getOrDefault(from,List.of())){
                            if(!seen.add(type))continue;
                            add(object("kind","parent","owner",type,"child",from,"root",start,
                                "path",origins.get(from).get(0),"origins",origins.getOrDefault(type,List.of()),
                                "resolved",graph.containsKey(type)));
                            pending.add(type);
                        }
                    }
                }
            }else if(r.op.equals("children")){
                for(String child:new TreeSet<>(graph.keySet())){
                    String parent=ancestor(child);
                    if(parent!=null)for(String path:origins.get(child))
                        add(object("kind","subtype","owner",child,"ancestor",parent,
                                   "direct",graph.get(child).contains(parent),"path",path));
                    if(limited)break;
                }
            }else scan(false);
        }
        return object("ok",errors==0,"op",r.op,"query",r.query,"namespace",r.namespace,
                      "rows",rows,"limited",limited,"offset",r.offset,"nextOffset",limited?r.offset+rows.size():null,
                      "complete",errors==0&&!limited&&nestedSkipped.isEmpty(),"archives",r.jars.length,
                      "nestedRead",nestedRead.size(),"skippedNested",nestedSkipped.size(),"classesRead",scanned,
                      "mappingHits",aliases.size(),"errors",errors,"issues",issues);
    }
    public static void main(String[] args) throws Exception {
        Gson gson=new GsonBuilder().disableHtmlEscaping().create();
        var req=gson.fromJson(new InputStreamReader(System.in,StandardCharsets.UTF_8),Request.class);
        System.out.println(gson.toJson(new Navigator(req).run()));
    }
}
