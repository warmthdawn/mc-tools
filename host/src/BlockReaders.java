package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Optional trusted Forge-side extensions. Register at mod startup. The reader
 * runs synchronously on the local server thread. Do not retain live objects,
 * mutate the world or perform blocking I/O. Return null for unsupported targets.
 * This Java interface is for installed mods, never sent over the local socket.
 */
public final class BlockReaders {
    private BlockReaders() {}
    public static final int API=1;
    @FunctionalInterface
    public interface Reader {
        JsonObject read(BlockEntity target,Direction face);
    }
    record Entry(boolean sided,Reader reader) {}
    private static final Map<String,Entry> readers=new TreeMap<>();
    public static synchronized boolean register(int api,String name,boolean sided,Reader reader) {
        if (api!=API || name==null || name.length()>96 || !name.matches("[a-z][a-z0-9_.-]*:[a-z][a-z0-9_./-]*") ||
                Set.of("forge","be","mcbench","minecraft").contains(name.split(":")[0]) ||
                reader==null || readers.size()>=64) return false;
        return readers.putIfAbsent(name,new Entry(sided,reader))==null;
    }
    static synchronized boolean builtin(String id){return readers.containsKey(id);}
    static synchronized Map<String,Entry> snapshot() {
        var result=new TreeMap<>(readers);
        result.putAll(ProjectPlugins.active.blocks);
        return Collections.unmodifiableMap(result);
    }
    // Bounded plain data. A plugin cannot overwrite status, source, face or tick.
    private static void check(JsonElement value,int depth,int[] budget) {
        if (depth>5 || --budget[0]<0) throw new IllegalArgumentException();
        if (value.isJsonArray()) {
            for (var v:value.getAsJsonArray()) check(v,depth+1,budget);
        } else if (value.isJsonObject()) {
            for (var e:value.getAsJsonObject().entrySet()) {
                if (!e.getKey().matches("[a-zA-Z][a-zA-Z0-9_]{0,63}")) throw new IllegalArgumentException();
                check(e.getValue(),depth+1,budget);
            }
        } else if (!value.isJsonNull()) {
            if (value.getAsString().length()>1024 ||
                value.getAsJsonPrimitive().isNumber() && !Double.isFinite(value.getAsDouble()))
                throw new IllegalArgumentException();
        }
    }
    static JsonObject bounded(JsonObject data) {
        check(data,0,new int[]{512});
        if (data.toString().length()>8192) throw new IllegalArgumentException();
        return Wire.obj("status","ok","data",data.deepCopy());
    }
    static JsonObject read(Entry entry,BlockEntity target,Direction face) {
        try {
            var data=entry.reader().read(target,face);
            if (data==null) return Wire.obj("status","absent");
            return bounded(data);
        } catch (RuntimeException | LinkageError e) {
            return Wire.obj("status","reader_error");
        }
    }
}
