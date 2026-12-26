package dev.mcbench;

import com.google.gson.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import static dev.mcbench.Wire.*;

// Intersect orthogonal rays with a single block's outline, at a local origin.
// The result is only a candidate. Never pass this synthetic ray to game input.
final class SurfaceProbe {
    private static Vec3 position(String face,double u,double v,double d) {
        return switch (face) {
            case "north" -> new Vec3(1-u,1-v,d);
            case "south" -> new Vec3(u,1-v,1-d);
            case "east" -> new Vec3(1-d,1-v,1-u);
            case "west" -> new Vec3(d,1-v,u);
            case "up" -> new Vec3(u,1-d,v);
            case "down" -> new Vec3(u,d,1-v);
            default -> throw fail("bad_face");
        };
    }
    static JsonArray project(VoxelShape outline,String face,JsonElement points) {
        if (points==null || !points.isJsonArray()) throw fail("bad_samples");
        var uv=points.getAsJsonArray();
        if (uv.size()<1 || uv.size()>64) throw fail("bad_samples");
        var rows=new JsonArray();
        for (var entry:uv) {
            if (!entry.isJsonArray() || entry.getAsJsonArray().size()!=2) throw fail("bad_samples");
            var pair=entry.getAsJsonArray();
            double u=PointTarget.unit(pair.get(0)),v=PointTarget.unit(pair.get(1));
            var from=position(face,u,v,-1);
            var to=position(face,u,v,2);
            var result=outline.m_83220_(from,to,BlockPos.f_121853_);
            if (result==null) {
                rows.add(obj("uv",pair,"status","gap"));
                continue;
            }
            var hit=PointTarget.read(result);
            double depth=switch (face) {
                case "north" -> hit.z();
                case "south" -> 1-hit.z();
                case "east" -> 1-hit.x();
                case "west" -> hit.x();
                case "up" -> 1-hit.y();
                case "down" -> hit.y();
                default -> throw fail("bad_face");
            };
            if (hit.inside() || !face.equals(hit.face()) || !(depth>=0 && depth<=1)) {
                rows.add(obj("uv",pair,"status","outside"));
                continue;
            }
            rows.add(obj("uv",pair,"status","hit","local",new double[]{hit.x(),hit.y(),hit.z()},"depth",depth));
        }
        return rows;
    }
}
