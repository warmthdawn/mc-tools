package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import static dev.mcbench.Wire.*;

// A target is a constraint on Minecraft's hit. It never creates a hit result.
record PointTarget(String face,double x,double y,double z,double tolerance,
                   boolean checkItem,String item,Boolean sneaking,String region,Map<String,String> state) {
    static double unit(JsonElement n) {
        if (n==null || !n.isJsonPrimitive() || !n.getAsJsonPrimitive().isNumber()) throw fail("bad_point");
        double v=n.getAsDouble();
        if (!Double.isFinite(v) || v<0 || v>1) throw fail("bad_point");
        return v;
    }
    static PointTarget parse(JsonObject args) {
        if (!args.has("ref") || !args.has("point") || !args.get("point").isJsonObject()) throw fail("bad_point");
        JsonObject p=args.getAsJsonObject("point");
        if (!Set.of("face","local","tolerance","item","sneaking","region","state").containsAll(p.keySet())) throw fail("bad_point");
        String face=str(p,"face");
        if (!Set.of("north","south","up","down","east","west").contains(face)) throw fail("bad_face");
        if (!p.has("local") || !p.get("local").isJsonArray()) throw fail("bad_point");
        var a=p.getAsJsonArray("local");
        double t=unit(p.get("tolerance"));
        if (a.size()!=3 || t<=0 || t>1.0/16) throw fail("bad_point");
        String item=p.has("item") && !p.get("item").isJsonNull()?str(p,"item"):null;
        if (item!=null && !item.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) throw fail("bad_item");
        Boolean sneaking=null;
        if (p.has("sneaking")) {
            if (!p.get("sneaking").isJsonPrimitive() || !p.getAsJsonPrimitive("sneaking").isBoolean()) throw fail("bad_sneaking");
            sneaking=p.get("sneaking").getAsBoolean();
        }
        String region=p.has("region")?str(p,"region"):null;
        if (region!=null && !HudReaders.valid(1,region)) throw fail("bad_region");
        var state=new HashMap<String,String>();
        if (p.has("state")) {
            if (!p.get("state").isJsonObject()) throw fail("bad_state");
            var values=p.getAsJsonObject("state");
            if (values.size()<1 || values.size()>8) throw fail("bad_state");
            for (var e:values.entrySet()) {
                var value=e.getValue();
                if (!e.getKey().matches("[a-z0-9_]{1,64}") || !value.isJsonPrimitive() ||
                    !value.getAsJsonPrimitive().isString() || !value.getAsString().matches("[a-z0-9_.-]{1,64}"))
                    throw fail("bad_state");
                state.put(e.getKey(),value.getAsString());
            }
        }
        return new PointTarget(face,unit(a.get(0)),unit(a.get(1)),unit(a.get(2)),t,p.has("item"),item,sneaking,region,Map.copyOf(state));
    }
    Vec3 at(BlockPos pos) {
        return new Vec3(pos.m_123341_()+x,pos.m_123342_()+y,pos.m_123343_()+z);
    }
    record Hit(String face,double x,double y,double z,boolean inside) {
        JsonObject json() {return obj("face",face,"local",new double[]{x,y,z},"inside",inside);}
    }
    static Hit read(BlockHitResult hit) {
        var p=hit.m_82425_();
        var world=hit.m_82450_();
        return new Hit(hit.m_82434_().name().toLowerCase(Locale.ROOT),
            world.f_82479_-p.m_123341_(), world.f_82480_-p.m_123342_(), world.f_82481_-p.m_123343_(), hit.m_82436_());
    }
    void require(Hit hit) {
        if (hit==null) throw fail("wrong_target");
        if (hit.inside()) throw fail("inside_shape");
        if (!face.equals(hit.face())) throw fail("wrong_face");
        if (!(Math.abs(x-hit.x())<=tolerance && Math.abs(y-hit.y())<=tolerance && Math.abs(z-hit.z())<=tolerance))
            throw fail("wrong_point");
    }
    void requireHand(String held,boolean shift) {
        if (checkItem && !Objects.equals(item,held)) throw fail("wrong_item");
        if (sneaking!=null && sneaking!=shift) throw fail("wrong_sneaking");
    }
    void requireState(Map<String,String> actual) {
        if (!actual.entrySet().containsAll(state.entrySet())) throw fail("wrong_state");
    }
}
