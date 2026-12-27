package dev.mcbenchbridge;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One process per generation. Only the bridge owns the worker's private pipes. */
public final class NodeWorker implements AutoCloseable {
    private static final ScheduledThreadPoolExecutor TIMER=new ScheduledThreadPoolExecutor(1,r->{
        Thread t=new Thread(r,"mcbench-plugin-deadline");t.setDaemon(true);return t;
    });
    static {TIMER.setRemoveOnCancelPolicy(true);}
    public static final class Failure extends RuntimeException {
        public final JsonObject detail;
        Failure(JsonObject detail){super(detail.toString());this.detail=detail;}
    }
    private final Process process;
    private final BufferedInputStream in;
    private final OutputStream out;
    public final JsonObject description;

    private static String path(String key){
        String value=System.getProperty(key,"");
        if(!Path.of(value).isAbsolute())throw new IllegalArgumentException("Expected absolute "+key);
        return value;
    }
    public NodeWorker(JsonObject env,boolean startup) throws IOException {
        var args=new JsonObject();
        args.addProperty("directory",path("mcbench.plugins"));
        args.addProperty("startup",startup);
        args.addProperty("trackStartup",!startup&&System.getProperty("mcbench.startup")!=null);
        args.add("env",env);
        var builder=new ProcessBuilder(path("mcbench.node"),path("mcbench.runtime"));
        // Never forward launch credentials or Node preload flags by default.
        builder.environment().keySet().retainAll(Set.of("PATH","HOME","LANG","LC_ALL","TMPDIR","SystemRoot","TEMP","TMP"));
        process=builder.start();
        // A game launcher may own the log file outside the child's filesystem
        // permissions. Relay diagnostics without handing the file to Node.
        Thread errors=new Thread(()->{
            try(var stream=process.getErrorStream()){stream.transferTo(System.err);}
            catch(IOException ignored){}
        },"mcbench-node-stderr");
        errors.setDaemon(true);
        errors.start();
        in=new BufferedInputStream(process.getInputStream());
        out=process.getOutputStream();
        try{description=exchange(args,5000).getAsJsonObject();}
        catch(RuntimeException e){close();throw e;}
    }
    public JsonElement call(String key,JsonObject snapshot,JsonObject args,boolean startup){
        var req=new JsonObject();
        req.addProperty("key",key);
        req.add("snapshot",snapshot);
        if(args!=null)req.add("args",args);
        return exchange(req,startup?1000:250);
    }
    private synchronized JsonElement exchange(JsonObject request,int timeout){
        if(!process.isAlive())throw new IllegalStateException("Plugin worker exited "+process.exitValue()+", reload plugins");
        var bytes=(request.toString()+"\n").getBytes(StandardCharsets.UTF_8);
        if(bytes.length>4*1024*1024)throw new IllegalArgumentException("Plugin request too large");
        var live=new AtomicBoolean(true);
        var stop=TIMER.schedule(()->{if(live.getAndSet(false))process.destroyForcibly();},timeout,TimeUnit.MILLISECONDS);
        try{
            out.write(bytes);
            out.flush();
            var line=new ByteArrayOutputStream();
            for(;;){
                int b=in.read();
                if(b<0)throw new EOFException();
                if(b=='\n')break;
                if(line.size()>=1024*1024)throw new IOException("Plugin response too large");
                line.write(b);
            }
            var reply=JsonParser.parseString(line.toString(StandardCharsets.UTF_8)).getAsJsonObject();
            if(reply.has("error")==reply.has("value"))throw new IOException("Malformed plugin response");
            if(!live.getAndSet(false))throw new IOException("Timed out");
            if(reply.has("error"))throw new Failure(reply.getAsJsonObject("error"));
            return reply.get("value");
        }catch(Failure e){throw e;}
        catch(IOException|RuntimeException e){
            boolean timedOut=!live.getAndSet(false);
            String reason="Plugin worker protocol error: "+e;
            if(timedOut)reason="Plugin timeout, reload plugins";
            else if(e instanceof EOFException){
                try{
                    if(process.waitFor(50,TimeUnit.MILLISECONDS))reason="Plugin worker exited "+process.exitValue()+", reload plugins";
                }catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            }
            close();
            throw new IllegalStateException(reason,e);
        }finally{live.set(false);stop.cancel(false);}
    }
    @Override public void close(){
        process.destroyForcibly();
        try{in.close();}catch(IOException ignored){}
        try{out.close();}catch(IOException ignored){}
    }
}
