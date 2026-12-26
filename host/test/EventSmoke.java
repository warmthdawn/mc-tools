package dev.mcbench;
import java.util.concurrent.*;
import static dev.mcbench.Wire.*;

public final class EventSmoke {
    public static void main(String[] args) throws Exception {
        Events queue=new Events(3);
        var start=queue.call("events.mark",obj());
        for(int i=1;i<=6;i++)queue.add(i%2==0?"block.hit":"menu.open","server","test",obj("n",i));
        var batch=queue.call("events.read",obj("kind","block","limit",1));
        if(num(batch.get("dropped"))!=3||num(batch.get("cursor"))!=4||!batch.get("more").getAsBoolean())throw new AssertionError(batch);
        var next=queue.call("events.read",obj("after",4,"kind","block"));
        if(num(next.get("cursor"))!=6||next.getAsJsonArray("rows").size()!=1)throw new AssertionError(next);
        var task=CompletableFuture.supplyAsync(()->queue.call("events.read",obj("after",6,"wait",2000,"kind","item")));
        queue.add("other","client","test",obj());
        queue.add("item.craft","server","test",obj());
        var result=task.get(1,TimeUnit.SECONDS);
        if(num(result.get("cursor"))!=8||result.getAsJsonArray("rows").size()!=1)throw new AssertionError(result);
        var filter=obj("stack",obj("id","demo:apple"),"pos",new int[]{1,2,3});
        queue.add("item.craft","server","test",obj("stack",obj("id","demo:pear"),"pos",new int[]{1,2,3}));
        queue.add("item.craft","server","test",obj("stack",obj("id","demo:apple","count",2),"pos",new int[]{1,2,3}));
        queue.add("item.craft","server","test",obj("stack",obj("id","demo:apple"),"pos",new int[]{1,2,4}));
        var hit=queue.call("events.read",obj("after",8,"where",filter,"limit",1));
        if(num(hit.get("cursor"))!=10||hit.getAsJsonArray("rows").size()!=1)throw new AssertionError(hit);
        var rest=queue.call("events.read",obj("after",10,"where",filter));
        if(num(rest.get("cursor"))!=11||rest.getAsJsonArray("rows").size()!=0)throw new AssertionError(rest);
        try{queue.call("events.read",obj("where",obj("tooBig",new int[33])));throw new AssertionError();}
        catch(Fault fault){if(!"bad_where".equals(fault.getMessage()))throw fault;}
        queue.reset();
        try{queue.call("events.read",start);throw new AssertionError();}
        catch(Fault fault){if(!"stale_stream".equals(fault.getMessage()))throw fault;}
    }
}
