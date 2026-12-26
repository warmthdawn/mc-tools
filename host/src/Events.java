package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static dev.mcbench.Wire.*;

// Only immutable JSON snapshots enter this buffer. The waiting reader is a wire worker.
final class Events {
    static final Events live=new Events(1024);
    static final List<String> OPS=List.of("events.mark","events.read");
    private record Row(int sequence,String kind,String side,JsonObject json) {}
    private final int capacity;
    private final ArrayDeque<Row> rows=new ArrayDeque<>();
    private int sequence;
    private String stream=UUID.randomUUID().toString();
    Events(int capacity){this.capacity=capacity;}

    synchronized void reset(){
        rows.clear();sequence=0;
        stream=UUID.randomUUID().toString();
        notifyAll();
    }
    synchronized void add(String kind,String side,String source,JsonObject data){
        if(sequence==Integer.MAX_VALUE)reset();
        int number=++sequence;
        if(rows.size()==capacity)rows.removeFirst();
        rows.addLast(new Row(number,kind,side,obj("seq",number,"at",System.currentTimeMillis(),
            "kind",kind,"side",side,"source",source,"data",data)));
        notifyAll();
    }
    // This runs under the same lock as the tick producer. Bound filter work before scanning.
    private static int check(JsonElement v,int depth,int left){
        if(depth>6||left<=0)throw fail("bad_where");
        left--;
        if(v.isJsonObject()){
            for(var entry:v.getAsJsonObject().entrySet()){
                if(entry.getKey().length()>128)throw fail("bad_where");
                left=check(entry.getValue(),depth+1,left);
            }
        }else if(v.isJsonArray()){
            for(var item:v.getAsJsonArray())left=check(item,depth+1,left);
        }else if(v.isJsonPrimitive()&&v.getAsString().length()>512)throw fail("bad_where");
        return left;
    }
    private static boolean matches(JsonElement actual,JsonElement expected){
        if(actual==null)return false;
        if(!expected.isJsonObject())return expected.equals(actual);
        if(!actual.isJsonObject())return false;
        for(var field:expected.getAsJsonObject().entrySet()){
            if(!matches(actual.getAsJsonObject().get(field.getKey()),field.getValue()))return false;
        }
        return true;
    }
    synchronized JsonObject call(String op,JsonObject a){
        if(op.equals("events.mark"))return obj("stream",stream,"cursor",sequence);
        if(!op.equals("events.read"))throw fail("unsupported");
        String expected=a.has("stream")?str(a,"stream"):stream;
        int after=a.has("after")?num(a.get("after")):0;
        int limit=a.has("limit")?num(a.get("limit")):64;
        int wait=a.has("wait")?num(a.get("wait")):0;
        String kind=a.has("kind")?str(a,"kind"):"";
        String side=a.has("side")?str(a,"side"):"";
        var where=a.get("where");
        if(where!=null){
            if(!where.isJsonObject())throw fail("bad_where");
            check(where,0,33);
        }
        if(!stream.equals(expected))throw fail("stale_stream");
        if(after<0||after>sequence)throw fail("bad_cursor");
        if(limit<1||limit>256||wait<0||wait>30000||kind.length()>128)throw fail("bad_filter");
        if(!Set.of("","client","server","host").contains(side))throw fail("bad_side");
        long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(wait);
        for(;;){
            if(!stream.equals(expected))throw fail("stale_stream");
            int first=rows.isEmpty()?sequence+1:rows.getFirst().sequence();
            int dropped=Math.max(0,first-after-1);
            var found=new JsonArray();
            int cursor=after;
            for(var row:rows){
                if(row.sequence()<=after)continue;
                cursor=row.sequence();
                if(!kind.isEmpty()&&!row.kind().equals(kind)&&!row.kind().startsWith(kind+"."))continue;
                if(!side.isEmpty()&&!row.side().equals(side))continue;
                if(where!=null&&!matches(row.json().get("data"),where))continue;
                found.add(row.json());
                if(found.size()==limit)break;
            }
            long remaining=until-System.nanoTime();
            if(remaining<=0||found.size()>0||dropped>0){
                return obj("stream",stream,"cursor",cursor,"dropped",dropped,"more",cursor<sequence,"rows",found);
            }
            // Skip already scanned unrelated events without losing a matching event on wakeup.
            after=cursor;
            try{TimeUnit.NANOSECONDS.timedWait(this,remaining);}
            catch(InterruptedException ex){Thread.currentThread().interrupt();throw fail("cancelled");}
        }
    }
}
