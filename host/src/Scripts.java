package dev.mcbench;

import com.google.gson.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import static dev.mcbench.Wire.*;

// Registered adapters operate on the matching game thread. Only JSON crosses the Host boundary.
public final class Scripts {
    public interface Adapter {
        void query(String topic,View page);
        JsonObject check(String file,String text,String stage);
    }
    private static final Map<String,Adapter> installed=new ConcurrentHashMap<>();
    private static final Map<String,List<String>> topics=Map.of(
        "kubejs",List.of("events","globals","members","recipe","scripts"),
        "crt",List.of("classes","globals","members","brackets","loaders"));
    public static void register(String engine,Adapter adapter){
        if(!topics.containsKey(engine)||installed.putIfAbsent(engine,adapter)!=null)throw new IllegalArgumentException(engine);
    }
    static List<String> operations(){
        var result=new ArrayList<String>();
        for(var engine:new TreeSet<>(installed.keySet())){
            for(var topic:topics.get(engine))result.add(engine+"."+topic);
            result.add("dev."+engine);
        }
        return result;
    }
    static boolean matches(String op){
        return op.startsWith("kubejs.")||op.startsWith("crt.")||op.equals("dev.kubejs")||op.equals("dev.crt");
    }
    static boolean client(String op,JsonObject a){
        return op.startsWith("kubejs.")&&a.has("stage")&&str(a,"stage").equals("client");
    }
    public static JsonObject data(Object... pairs){return obj(pairs);}
    public static RuntimeException error(String code){return fail(code);}
    public static JsonObject problem(String code,String message,int line,int column){
        if(message==null)message=code;
        return obj("code",code,"severity","error","message",message.substring(0,Math.min(message.length(),2000)),
            "line",line>0?line:null,"column",column>0?column:null);
    }
    public static JsonObject checked(String source,String stage,List<JsonObject> diagnostics,String... limits){
        return obj("source",source,"stage",stage,"diagnostics",diagnostics.stream().limit(64).toList(),
            "truncated",diagnostics.size()>64,"limits",limits);
    }
    public static JsonObject method(String name,Method method,int skip){
        var parameters=new JsonArray();
        var ps=method.getParameters();
        for(int i=skip;i<ps.length;i++){
            var p=ps[i];
            parameters.add(obj("name",p.isNamePresent()?p.getName():null,"type",p.getParameterizedType().getTypeName(),
                "varargs",p.isVarArgs()));
        }
        return obj("id",name,"kind","method","owner",method.getDeclaringClass().getName(),"java",method.getName(),
            "parameters",parameters,"returns",method.getGenericReturnType().getTypeName(),
            "static",Modifier.isStatic(method.getModifiers()));
    }
    public static final class View {
        final GameQueries.Page page;
        private final JsonObject args;
        private final Set<String> candidates=new LinkedHashSet<>();
        View(JsonObject args){this.args=args;this.page=new GameQueries.Page(args);}
        public String arg(String key,String fallback){return args.has(key)?str(args,key):fallback;}
        public boolean exact(){return page.exact!=null;}
        public boolean matches(String id){return page.match(id,id);}
        public void skipped(){page.skipped++;}
        public boolean add(String id,JsonObject row){
            if(exact()&&page.offset==0&&page.rows.isEmpty()&&candidates.size()<4096&&
                id.length()<=96&&Math.abs(id.length()-page.exact.length())<=3)candidates.add(id);
            row.addProperty("id",id);
            return page.offer(id,id,row);
        }
        // Only suggest names observed in this stage and scope. Never treat a suggestion as a hit.
        List<String> suggestions(){
            if(!exact()||page.exact.isBlank()||page.exact.length()>96||!page.rows.isEmpty())return List.of();
            var target=page.exact.toLowerCase(Locale.ROOT);
            int limit=Math.min(3,1+target.length()/6);
            var closest=new TreeMap<Integer,List<String>>();
            for(String name:candidates){
                int score=distance(target,name.toLowerCase(Locale.ROOT),limit);
                if(score<=limit)closest.computeIfAbsent(score,k->new ArrayList<>()).add(name);
            }
            return closest.values().stream().flatMap(list->list.stream().sorted()).limit(3).toList();
        }
        // Bounded edit distance including adjacent transpositions.
        private static int distance(String a,String b,int limit){
            int n=b.length();
            if(Math.abs(a.length()-n)>limit)return limit+1;
            int[] older=new int[n+1],prev=new int[n+1],curr=new int[n+1];
            for(int j=0;j<=n;j++)prev[j]=j;
            for(int i=1;i<=a.length();i++){
                int best=curr[0]=i;
                for(int j=1;j<=n;j++){
                    int v=Math.min(Math.min(prev[j]+1,curr[j-1]+1),prev[j-1]+(a.charAt(i-1)==b.charAt(j-1)?0:1));
                    if(i>1&&j>1&&a.charAt(i-1)==b.charAt(j-2)&&a.charAt(i-2)==b.charAt(j-1))
                        v=Math.min(v,older[j-2]+1);
                    best=Math.min(best,curr[j]=v);
                }
                if(best>limit)return limit+1;
                int[] reuse=older;older=prev;prev=curr;curr=reuse;
            }
            return prev[n];
        }
        public void methods(List<JsonObject> rows){
            rows.sort(Comparator.comparing((JsonObject r)->str(r,"id")).thenComparing(Object::toString));
            for(var row:rows)if(!add(str(row,"id"),row))break;
        }
    }
    static JsonObject dispatch(String op,JsonObject a){
        var parts=op.split("[.]",2);
        String engine=parts[0].equals("dev")?parts[1]:parts[0];
        var adapter=installed.get(engine);
        if(adapter==null)throw fail("script_adapter_unavailable");
        String stage=a.has("stage")?str(a,"stage"):(engine.equals("crt")?"crafttweaker":"server");
        if(!stage.matches("[a-zA-Z0-9_.-]{1,128}"))throw fail("bad_stage");
        if(engine.equals("kubejs")&&!Set.of("startup","server","client").contains(stage))throw fail("bad_stage");
        if(parts[0].equals("dev")){
            String path=str(a,"path"),content=str(a,"content");
            if(path.length()>1024||content.length()>524288)throw fail("candidate_too_large");
            return adapter.check(path,content,stage);
        }
        if(!topics.get(engine).contains(parts[1]))throw fail("unsupported");
        var view=new View(a);
        adapter.query(parts[1],view);
        var result=view.page.result(op);
        var suggestions=view.suggestions();
        if(!suggestions.isEmpty())result.add("suggestions",JSON.toJsonTree(suggestions));
        result.addProperty("stage",stage);
        return result;
    }
}
