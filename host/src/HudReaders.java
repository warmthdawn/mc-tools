package dev.mcbench;

import java.util.*;
import java.util.function.*;
import com.google.gson.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import static dev.mcbench.Wire.*;

// Client-side SPI for trusted installed mods. Register once at client setup.
// Readers return bounded frame-local data. A named guard can only veto input.
public final class HudReaders {
    private HudReaders() {}
    public static final int API=1;
    private static final Map<String,Supplier<JsonObject>> readers=new TreeMap<>();
    private static final Map<String,BiPredicate<BlockHitResult,InteractionHand>> guards=new TreeMap<>();
    static boolean valid(int version,String id) {
        return version==API && id!=null && id.length()<=96 && id.matches("[a-z][a-z0-9_.-]*:[a-z][a-z0-9_./-]*")
            && !Set.of("minecraft","forge","mcbench").contains(id.split(":")[0]);
    }
    public static synchronized boolean register(int version,String id,Supplier<JsonObject> reader) {
        return valid(version,id) && reader!=null && readers.size()<16 && readers.putIfAbsent(id,reader)==null;
    }
    public static synchronized boolean guard(int version,String id,BiPredicate<BlockHitResult,InteractionHand> test) {
        return valid(version,id) && test!=null && guards.size()<64 && guards.putIfAbsent(id,test)==null;
    }
    static synchronized boolean builtin(String id){return readers.containsKey(id);}
    private static synchronized Map<String,Supplier<JsonObject>> snapshot(){
        var all=new TreeMap<>(readers);
        all.putAll(ProjectPlugins.active.hud);
        return all;
    }
    static synchronized JsonObject describe() {
        return obj("readers",List.copyOf(snapshot().keySet()),"regions",List.copyOf(guards.keySet()));
    }
    static void require(String id,BlockHitResult hit,InteractionHand hand) {
        if (id==null) return;
        BiPredicate<BlockHitResult,InteractionHand> check;
        synchronized (HudReaders.class) {check=guards.get(id);}
        if (check==null) throw fail("unknown_region");
        boolean accept;
        try {accept=check.test(hit,hand);}
        catch (RuntimeException | LinkageError e) {throw fail("region_error");}
        if (!accept) throw fail("wrong_region");
    }
    static JsonObject sample() {
        var result=new JsonObject();
        snapshot().forEach((id,provider)->{
            try {
                var data=provider.get();
                if(data!=null)result.add(id,BlockReaders.bounded(data));
            }
            catch (RuntimeException | LinkageError e) {result.add(id,obj("status","reader_error"));}
        });
        return result;
    }
}
