import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.objectweb.asm.commons.Remapper;

/** Mapping rows are namespace triples, keyed by owner, name and JVM descriptor. */
final class Names {
    record Key(String owner, String name, String descriptor) {
        public String toString() {
            return owner.replace('/','.')+(name.isEmpty()?"":"#"+name+
                (descriptor.isEmpty() || descriptor.startsWith("(")?"":":")+descriptor);
        }
    }
    record Row(String kind, Key named, Key srg, Key obf) {
        static Row read(String line) {
            var f=line.split("\t",-1);
            return new Row(f[0], new Key(f[1],f[2],f[3]), new Key(f[1],f[4],f[3]),new Key(f[5],f[6],f[7]));
        }
        Key in(String ns) {
            return switch(ns){case "srg"->srg; case "obf"->obf; case "named"->named;
                default -> throw new IllegalArgumentException("unknown namespace "+ns);};
        }
    }
    record Query(String owner,String name,String descriptor) {
        static Query parse(String value){
            String[] parts=value.split("#",2);
            String owner=parts[0].replace('.','/'), member=parts.length==1?"":parts[1];
            int pos=member.indexOf('(');
            if(pos<0) pos=member.indexOf(':');
            String desc=pos<0?"":member.substring(pos+(member.charAt(pos)==':'?1:0));
            if(owner.isEmpty() || parts.length==2 && (member.isBlank() || pos==0))
                throw new IllegalArgumentException("expected Owner[#member(descriptor)]");
            return new Query(owner, pos<0?member:member.substring(0,pos),desc);
        }
        boolean ownerMatches(String o) {
            return owner.equals(o) || (!owner.contains("/") && o.endsWith("/"+owner));
        }
        boolean matches(Key k) {
            return ownerMatches(k.owner) && (name.isEmpty() || name.equals(k.name)) &&
                (descriptor.isEmpty() || descriptor.equals(k.descriptor) ||
                (descriptor.endsWith(")") && k.descriptor.startsWith(descriptor)));
        }
        boolean matches(Row r) {
            return matches(r.named)||matches(r.srg)||matches(r.obf);
        }
    }
    static List<Row> lookup(String file, Query query) throws IOException {
        List<Row> rows=new ArrayList<>();
        if(file==null) return rows;
        try(var lines=Files.lines(Path.of(file))){
            lines.filter(s->s.startsWith("C\t")==query.name.isEmpty())
                 .filter(s->s.contains(query.owner)).map(Row::read).filter(query::matches).forEach(rows::add);
        }
        return rows;
    }
    static Remapper remapper(String file,String ns,Map<String,List<String>> parents) throws IOException {
        var mappings=new HashMap<Key,String>();
        var classes=new HashMap<String,String>();
        try(var lines=Files.lines(Path.of(file))){
            lines.map(Row::read).forEach(r->{
                Key key=r.in(ns);
                classes.put(key.owner,r.named.owner);
                if(!key.name.equals(r.named.name)) mappings.put(key,r.named.name);
            });
        }
        return new Remapper() {
            public String map(String name){return classes.getOrDefault(name,name);}
            private String resolve(String owner,String name,String desc) {
                String direct=mappings.get(new Key(owner,name,desc));
                if(direct!=null) return direct;
                if(!parents.containsKey(owner)) return name;
                var pending=new ArrayDeque<>(parents.get(owner));
                var seen=new HashSet<String>();
                var candidates=new HashSet<String>();
                while(!pending.isEmpty()){
                    String p=pending.remove();
                    if(!seen.add(p))continue;
                    String mapped=mappings.get(new Key(p,name,desc));
                    if(mapped!=null)candidates.add(mapped);
                    else pending.addAll(parents.getOrDefault(p,List.of()));
                }
                return candidates.size()==1?candidates.iterator().next():name;
            }
            public String mapMethodName(String o,String n,String d){return resolve(o,n,d);}
            public String mapFieldName(String o,String n,String d){return resolve(o,n,d);}
        };
    }
}
