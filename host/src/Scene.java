package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import static dev.mcbench.Wire.*;
import static dev.mcbench.GameQueries.*;

final class Scene {
    static final List<String> OPS=List.of("world.entities","world.players");
    static JsonObject entity(Entity e){
        var row=obj("id",BuiltInRegistries.f_256780_.m_7981_(e.m_6095_()).toString(),
            "uuid",e.m_20148_().toString(),"name",e.m_7755_().getString(),
            "pos",new double[]{e.m_20185_(),e.m_20186_(),e.m_20189_()},"yaw",e.m_146908_(),"pitch",e.m_146909_(),
            "dimension",e.m_9236_().m_46472_().m_135782_().toString(),"alive",e.m_6084_(),
            "implementation",e.getClass().getName());
        if(e instanceof LivingEntity living){
            row.addProperty("health",living.m_21223_());
            row.addProperty("maxHealth",living.m_21233_());
        }
        if(e instanceof Player player){
            row.addProperty("food",player.m_36324_().m_38702_());
            row.addProperty("creative",player.m_7500_());
            row.addProperty("spectator",player.m_5833_());
            row.addProperty("sneaking",player.m_6144_());
            row.addProperty("sprinting",player.m_20142_());
            row.add("mainHand",stack(player.m_21205_()));
            row.add("offHand",stack(player.m_21206_()));
        }
        return row;
    }
    static JsonObject read(ServerLevel level,JsonObject a,String op){
        boolean players=op.equals("world.players");
        var page=new Page(a);
        String uuid=a.has("uuid")?str(a,"uuid"):null;
        var center=a.getAsJsonArray("center");
        int radius=number(a,"radius",16,512);
        if(center!=null && center.size()!=3 || center==null && a.has("radius"))throw fail("bad_center");
        Iterable<? extends Entity> all=players?level.m_7654_().m_6846_().m_11314_():level.m_8583_();
        for(var entity:all){
            if(players&&entity.m_9236_()!=level)continue;
            if(uuid!=null && !uuid.equals(entity.m_20148_().toString()))continue;
            if(center!=null && entity.m_20275_(center.get(0).getAsDouble(),center.get(1).getAsDouble(),
                    center.get(2).getAsDouble())>(double)radius*radius)continue;
            var row=entity(entity);
            if(!page.offer(str(row,"id"),str(row,"id")+" "+str(row,"name"),row))break;
        }
        var result=page.result("server.loadedEntities");
        result.addProperty("dimension",level.m_46472_().m_135782_().toString());
        return result;
    }

}
