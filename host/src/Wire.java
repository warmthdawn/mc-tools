package dev.mcbench;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.*;
import java.util.function.Supplier;

// Owner-only local socket. Sessions use sequential request IDs, one line per frame.
final class Wire {
    static final Gson JSON=new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
    static final int VERSION=1;
    private static final String INSTANCE=java.util.UUID.randomUUID().toString();
    static final int MAX_INPUT=4*1024*1024;
    static final class Fault extends RuntimeException {
        final boolean sent;
        Fault(String code,boolean sent) {super(code);this.sent=sent;}
    }
    static Fault fail(String code) {return new Fault(code,false);}
    static Fault uncertain() {return new Fault("unconfirmed",true);}
    static JsonObject obj(Object... pairs) {
        JsonObject v=new JsonObject();
        for (int i=0;i<pairs.length;i+=2) v.add((String)pairs[i],JSON.toJsonTree(pairs[i+1]));
        return v;
    }
    static String str(JsonObject o,String key) {
        var v=o.get(key);
        if (v==null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()) throw fail("bad_"+key);
        return v.getAsString();
    }
    static int num(JsonElement v) {
        if (v==null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) throw fail("bad_number");
        try {return v.getAsBigDecimal().intValueExact();} catch (ArithmeticException e) {throw fail("bad_number");}
    }
    interface Session { JsonElement call(String op,JsonObject args); }
    static String read(InputStream in) throws IOException {
        var bytes=new ByteArrayOutputStream();
        for (;;) {
            int c=in.read();
            if (c<0) return null;
            if (c=='\n') return bytes.toString(StandardCharsets.UTF_8);
            if (bytes.size()>=MAX_INPUT) throw new IOException("oversized frame");
            bytes.write(c);
        }
    }
    static void serve(SocketChannel socket,Supplier<Session> factory,ScheduledExecutorService timer) throws IOException {
        var input=new BufferedInputStream(Channels.newInputStream(socket));
        var output=Channels.newOutputStream(socket);
        Session session=null;
        int expected=1;
        for (;;) {
            // Expire idle clients only. Never cut off an active action or subscription.
            var expiry=timer.schedule(()->{try{socket.close();}catch(IOException ignored){}},30,TimeUnit.MINUTES);
            String line;
            try{line=read(input);}finally{expiry.cancel(false);}
            if(line==null)return;
            int id=expected++;
            JsonObject response;
            try {
                var req=JsonParser.parseString(line).getAsJsonObject();
                if (num(req.get("id"))!=id) throw fail("bad_sequence");
                String op=str(req,"op");
                var args=req.getAsJsonObject("args");
                if (args==null) throw fail("missing_args");
                JsonElement result;
                if (id==1) {
                    if (!op.equals("session.open") || num(args.get("version"))!=VERSION) throw fail("incompatible_protocol");
                    session=factory.get();
                    result=obj("version",VERSION,"instance",INSTANCE);
                } else {
                    if (session==null) throw fail("no_session");
                    result=Events.OPS.contains(op)?Events.live.call(op,args):session.call(op,args);
                }
                response=obj("id",id,"result",result);
            } catch (Fault e) {
                response=obj("id",id,"error",obj("code",e.getMessage(),"sent",e.sent));
            } catch (RuntimeException e) {
                response=obj("id",id,"error",obj("code","driver_error","kind",e.getClass().getSimpleName()));
            }
            byte[] data=(JSON.toJson(response)+"\n").getBytes(StandardCharsets.UTF_8);
            if (data.length>24*1024*1024)
                data=(JSON.toJson(obj("id",id,"error",obj("code","response_too_large","sent",true)))+"\n").getBytes(StandardCharsets.UTF_8);
            output.write(data);
            output.flush();
            if (session==null) return;
        }
    }
    static void listen(Path dir,Supplier<Session> factory) throws IOException {
        if (!dir.isAbsolute()) throw new IOException("mcbench.dir must be an absolute path");
        // Always create a fresh directory. Never reuse a socket or replace a file.
        Files.createDirectory(dir,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var path=dir.resolve("game.sock");
        var clients=new ThreadPoolExecutor(0,16,30,TimeUnit.SECONDS,new SynchronousQueue<>(),
            r->{var t=new Thread(r,"mcbench-client");t.setDaemon(true);return t;});
        try (var server=ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(path));
            Files.writeString(dir.resolve("ready"),Integer.toString(VERSION),StandardOpenOption.CREATE_NEW);
            System.out.println("[mcbench] listening in "+dir);
            var timer=new ScheduledThreadPoolExecutor(1,r->{var t=new Thread(r,"mcbench-expiry");t.setDaemon(true);return t;});
            timer.setRemoveOnCancelPolicy(true);
            try {
                for (;;) {
                    var client=server.accept();
                    try {
                        clients.execute(()->{
                            try(client){serve(client,factory,timer);}
                            catch(IOException ignored){}
                        });
                    } catch(RejectedExecutionException busy){client.close();}
                }
            } finally {timer.shutdownNow();}
        } finally {
            clients.shutdownNow();
            Files.deleteIfExists(dir.resolve("ready"));
            Files.deleteIfExists(path);
            Files.deleteIfExists(dir);
        }
    }
}
