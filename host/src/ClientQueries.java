package dev.mcbench;

import com.google.gson.JsonObject;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import static dev.mcbench.Wire.*;

final class ClientQueries {
    static final List<String> OPS=List.of("client.packs","client.mods","client.resource","client.item","client.bindings","dev.model","dev.pack");

    static JsonObject held(Minecraft mc,JsonObject a){
        ServerViews.fields(a,"slot","hand","nbt");
        if(a.has("slot")){
            if(a.has("hand"))throw fail("bad_filter");
            int slot=GameQueries.number(a,"slot",0,40);
            return label(mc,mc.f_91074_.m_150109_().m_8020_(slot),"slot:"+slot,a);
        }
        String hand=a.has("hand")?str(a,"hand"):"main";
        var stack=switch(hand){
            case "main" -> mc.f_91074_.m_21205_();
            case "off" -> mc.f_91074_.m_21206_();
            default -> throw fail("bad_hand");
        };
        return label(mc,stack,"hand:"+hand,a);
    }
    static JsonObject label(Minecraft mc,ItemStack stack,String variant,JsonObject a){
        String locale=mc.m_91102_().m_264236_();
        String source=variant.equals("default")?"client.defaultItem":"player.stack";
        if(stack.m_41619_())return obj("source",source,"variant",variant,"empty",true);
        var row=StackLabels.read(stack,variant,locale);
        row.addProperty("source",source);
        row.addProperty("count",stack.m_41613_());
        row.addProperty("descriptionKey",stack.m_41778_());
        row.addProperty("customName",PlatformClient.customName(stack));
        row.add("tags",JSON.toJsonTree(stack.m_204131_().map(t->t.f_203868_().toString()).limit(256).toList()));
        if(a.has("nbt")&&a.get("nbt").getAsBoolean()){
            var tag=Platform.itemData(stack,mc.f_91073_==null?null:mc.f_91073_.m_9598_());
            row.addProperty("snbt",tag==null?null:tag.toString());
        }
        return row;
    }
    static JsonObject call(Minecraft mc,String op,JsonObject a){
        return switch(op){
            case "dev.model" -> {
                var problems=new java.util.ArrayList<JsonObject>();
                try{net.minecraft.client.renderer.block.model.BlockModel.m_111463_(str(a,"content"));}
                catch(RuntimeException ex){problems.add(Scripts.problem("model_decode",ex.getMessage(),0,0));}
                yield Scripts.checked("client.blockModel","decode",problems,"no_baking","no_reload");
            }
            case "dev.pack" -> Candidates.json(op,a);
            case "client.mods" -> GameQueries.mods(a,"client");
            case "client.packs" -> GameQueries.packs(mc.m_91098_(),a,"client");
            case "client.resource" -> GameQueries.resource(mc.m_91098_(),a,"client");
            case "client.item" -> {
                ServerViews.fields(a,"id","nbt");
                var id=GameQueries.id(a,"id");
                var items=BuiltInRegistries.f_257033_;
                if(!items.m_7804_(id))throw fail("unknown_item");
                yield label(mc,items.m_7745_(id).m_7968_(),"default",a);
            }
            case "client.bindings" -> ActionViews.index(mc,a);
            default -> throw fail("unsupported");
        };
    }
}
