package dev.mcbench;

import java.util.*;
import java.util.concurrent.*;
import java.lang.reflect.*;
import com.google.gson.*;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.settings.KeyModifier;
import static dev.mcbench.Wire.*;

// Access the test device through the bootstrap loader, independent of Forge's game module layer.
final class VirtualInput {
    static final List<String> OPS=List.of("input.state","input.sequence","input.walk");
    private static final Class<?> DEVICE=bridge();
    private static volatile Sequence active;
    private static long ticks;
    private static Class<?> bridge(){
        if(!Workbench.enabled()||!Boolean.getBoolean("mcbench.virtual"))return null;
        try{return Class.forName("dev.mcbenchdevice.Input",true,null);}
        catch(ClassNotFoundException e){return null;}
    }
    static boolean enabled(){return DEVICE!=null&&Integer.getInteger("mcbench.input.routes",0)>0;}
    static Object invoke(Minecraft mc,String op,Object... args){
        if(!enabled())throw fail("virtual_input_required");
        Object[] values=new Object[args.length+1];
        values[0]=mc.m_91268_().m_85439_();
        Class<?>[] types=new Class<?>[values.length];
        types[0]=long.class;
        for(int i=0;i<args.length;i++){
            var o=args[i];
            values[i+1]=o;
            types[i+1]=o instanceof Integer?int.class:o instanceof Double?double.class:String.class;
        }
        try{return DEVICE.getMethod(op,types).invoke(null,values);}
        catch(InvocationTargetException e){throw fail("input_"+e.getCause().getClass().getSimpleName());}
        catch(ReflectiveOperationException e){throw fail("input_version");}
    }
    static JsonObject state(GameSession game,JsonObject args){
        var mc=game.mc;
        var w=mc.m_91268_();
        var out=obj("enabled",enabled(),"tick",ticks,"source","client.input","busy",active!=null,
            "window",new int[]{w.m_85443_(),w.m_85444_()},"pixels",new int[]{w.m_85441_(),w.m_85442_()},
            "gui",new int[]{w.m_85445_(),w.m_85446_()});
        if(enabled())out.add("device",JSON.toJsonTree(invoke(mc,"state")));
        if(args.has("id")){
            String id=str(args,"id");
            var keys=new HashSet<InputConstants.Key>();
            for(var mapping:mc.f_91066_.f_92059_)if(id.equals(mapping.m_90860_()))keys.add(mapping.getKey());
            var rows=new JsonArray();
            for(var mapping:mc.f_91066_.f_92059_){
                if(!keys.contains(mapping.getKey()))continue;
                rows.add(obj("id",mapping.m_90860_(),"key",mapping.getKey().m_84874_(),
                    "modifier",mapping.getKeyModifier().name(),"active",mapping.getKeyConflictContext().isActive(),
                    "requested",id.equals(mapping.m_90860_())));
                if(rows.size()>=64)break;
            }
            out.add("bindings",rows);
        }
        out.add("screen",game.ui.read());
        return out;
    }
    static void tick(Minecraft mc){
        if(!enabled())return;
        ++ticks;
        try{
            invoke(mc,"pump");
            if(active!=null)active.run();
        }catch(RuntimeException|LinkageError e){
            if(active!=null)active.abort("input_interrupted");
        }
    }
    static JsonObject request(GameSession game,String op,JsonObject args){
        return request(game,op,args,null);
    }
    static JsonObject request(GameSession game,String op,JsonObject args,Runnable beforeTap){
        if(op.equals("input.state"))return game.client(()->state(game,args));
        if(!enabled())throw fail("virtual_input_required");
        var seq=game.client(()->{
            if(active!=null)throw fail("input_busy");
            var s=new Sequence(game,args,op.equals("input.walk"));
            s.beforeTap=beforeTap;
            active=s;
            s.run();
            return s;
        });
        try{
            var receipt=seq.done.get(15,TimeUnit.SECONDS);
            if(op.equals("input.walk"))receipt.add("server",game.service(p->Scene.entity(p)));
            return receipt;
        }catch(InterruptedException|TimeoutException e){
            game.mc.execute(()->seq.abort("input_timeout"));
            throw new Fault("input_timeout",true);
        }catch(ExecutionException e){
            if(e.getCause() instanceof Fault f)throw f;
            throw uncertain();
        }
    }
    record Key(boolean mouse,int code){
        void send(Minecraft mc,int action){
            if(mouse)invoke(mc,"button",code,action);
            else invoke(mc,"key",code,0,action);
        }
    }
    record Step(String type,Key key,int waitTicks,double x,double y,String text){}
    private static final List<String> BUTTONS=List.of("left","right","middle","back","forward","aux6","aux7","aux8");
    static Key physical(InputConstants.Key k){
        int n=k.m_84873_();
        if(k.m_84868_()==InputConstants.Type.MOUSE&&n>=0&&n<=7)return new Key(true,n);
        if(k.m_84868_()!=InputConstants.Type.KEYSYM||n<32||n>348)throw fail("unbound_key");
        if(n==291||n==300)throw fail("reserved_key");
        return new Key(false,n);
    }
    static Key binding(Minecraft mc,String id,boolean confirm){
        var mappings=mc.f_91066_.f_92059_;
        KeyMapping found=null;
        for(var m:mappings){
            if(!id.equals(m.m_90860_())||!m.getKeyConflictContext().isActive())continue;
            if(found!=null)throw fail("ambiguous_binding");
            found=m;
        }
        if(found==null)throw fail("inactive_binding");
        if(found.getKeyModifier()!=KeyModifier.NONE)throw fail("modifier_required");
        if(!confirm)for(var other:mappings){
            if(other!=found&&other.getKey().equals(found.getKey())&&other.getKeyModifier()==KeyModifier.NONE
               &&other.getKeyConflictContext().isActive())throw fail("shared_binding");
        }
        return physical(found.getKey());
    }
    static double number(JsonObject a,String key,double limit){
        if(!a.has(key)||!a.getAsJsonPrimitive(key).isNumber())throw fail("bad_"+key);
        double n=a.get(key).getAsDouble();
        if(!Double.isFinite(n)||Math.abs(n)>limit)throw fail("bad_"+key);
        return n;
    }
    static final class Sequence {
        Runnable beforeTap;
        final CompletableFuture<JsonObject> done=new CompletableFuture<>();
        final List<Step> actions=new ArrayList<>();
        final GameSession game;
        final Minecraft mc;
        final Object screen;
        final long start=ticks,deadline=System.nanoTime()+14_000_000_000L;
        final int gw,gh;
        long wake;
        int cursor;
        boolean sent;
        double tx,ty,tz,tolerance;
        int max,still;
        double distance=Double.MAX_VALUE;
        Key forward;
        Sequence(GameSession game,JsonObject args,boolean walk){
            this.game=game;mc=game.mc;screen=mc.f_91080_;
            if(mc.m_91265_()!=null||mc.m_91104_())throw fail("overlay_or_pause");
            if(screen!=null){
                var ui=game.ui.read().getAsJsonObject();
                if(walk||!args.has("frame")||!str(ui,"frame").equals(str(args,"frame")))throw fail("stale_frame");
            }else if(args.has("frame"))throw fail("stale_frame");
            gw=mc.m_91268_().m_85445_();gh=mc.m_91268_().m_85446_();
            boolean confirm=args.has("confirm")&&args.get("confirm").getAsBoolean();
            if(walk){
                if(game.player.m_5833_()||!game.player.m_6084_())throw fail("invalid_player");
                var to=args.getAsJsonArray("to");
                if(to.size()!=3)throw fail("bad_position");
                tx=to.get(0).getAsDouble();ty=to.get(1).getAsDouble();tz=to.get(2).getAsDouble();
                if(!(game.player.m_20275_(tx,ty,tz)<=24*24)||Math.abs(ty-game.player.m_20186_())>1.25)throw fail("walk_out_of_range");
                tolerance=args.has("tolerance")?number(args,"tolerance",2):0.6;
                max=GameQueries.number(args,"maxTicks",100,160);
                if(tolerance<0.1||max<1)throw fail("bad_walk");
                forward=binding(mc,"key.forward",confirm);
            }else parse(args.getAsJsonArray("sequence"),confirm);
        }
        void parse(JsonArray list,boolean confirm){
            if(list==null||list.isEmpty()||list.size()>64)throw fail("bad_sequence");
            var held=new HashSet<Key>();
            int duration=0;
            for(var item:list){
                JsonObject a=item.getAsJsonObject();
                String type=str(a,"type");
                Key key=null;
                int wait=0;
                double x=0,y=0;
                String text=null;
                switch(type){
                    case "down","up","tap","repeat" -> {
                        ServerViews.fields(a,"type","key","button","binding");
                        if(a.size()!=2)throw fail("bad_input_target");
                        if(a.has("key")){
                            String name=str(a,"key");
                            try{key=physical(InputConstants.m_84851_(name.startsWith("key.")?name:"key.keyboard."+name));}
                            catch(IllegalArgumentException e){throw fail("bad_key");}
                        }else if(a.has("button")){
                            int b=BUTTONS.indexOf(str(a,"button"));
                            if(b<0)throw fail("bad_button");
                            key=new Key(true,b);
                        }else key=binding(mc,str(a,"binding"),confirm);
                        boolean valid=switch(type){
                            case "down" -> held.add(key);
                            case "up" -> held.remove(key);
                            case "repeat" -> !key.mouse()&&held.contains(key);
                            default -> !held.contains(key);
                        };
                        if(!valid)throw fail("bad_input_transition");
                    }
                    case "wait" -> {
                        ServerViews.fields(a,"type","ticks");
                        wait=num(a.get("ticks"));
                        if(wait<1||wait>160||(duration+=wait)>160)throw fail("bad_duration");
                    }
                    case "move" -> {
                        ServerViews.fields(a,"type","x","y");
                        x=number(a,"x",gw);y=number(a,"y",gh);
                        if(screen==null||x<0||y<0||x>=gw||y>=gh)throw fail("outside_gui");
                    }
                    case "moveBy","scroll" -> {
                        ServerViews.fields(a,"type","dx","dy");
                        int limit=type.equals("scroll")?20:4096;
                        x=a.has("dx")?number(a,"dx",limit):0;y=number(a,"dy",limit);
                    }
                    case "text" -> {
                        ServerViews.fields(a,"type","text");
                        text=str(a,"text");
                        if(screen==null||text.isEmpty()||text.length()>512||text.codePoints().anyMatch(Character::isISOControl))
                            throw fail("bad_text");
                    }
                    default -> throw fail("bad_input_action");
                }
                actions.add(new Step(type,key,wait,x,y,text));
            }
            if(!held.isEmpty())throw fail("unbalanced_input");
        }
        void run(){
            if(done.isDone())return;
            try{
                game.requireClient();
                if(System.nanoTime()>deadline){abort("input_timeout");return;}
                if(mc.f_91080_!=screen||mc.m_91265_()!=null||mc.m_91104_()||gw!=mc.m_91268_().m_85445_()
                    ||gh!=mc.m_91268_().m_85446_()){abort("view_changed");return;}
                if(forward!=null){walk();return;}
                if(ticks<wake)return;
                while(cursor<actions.size()){
                    var step=actions.get(cursor++);
                    if(step.type().equals("wait")){wake=ticks+step.waitTicks();return;}
                    if(beforeTap!=null&&step.type().equals("tap"))beforeTap.run();
                    if(!sent){game.sending();sent=true;}
                    perform(step);
                    if(mc.f_91080_!=screen&&cursor<actions.size()){abort("view_changed");return;}
                }
                complete("finished");
            }catch(RuntimeException|LinkageError e){
                if(sent)abort("input_interrupted");
                else{active=null;done.completeExceptionally(e);}
            }
        }
        void perform(Step step){
            switch(step.type()){
                case "down" -> step.key().send(mc,1);
                case "up" -> step.key().send(mc,0);
                case "repeat" -> step.key().send(mc,2);
                case "tap" -> {
                    step.key().send(mc,1);
                    if(mc.f_91080_==screen)step.key().send(mc,0);
                    else clear();
                }
                case "move" -> invoke(mc,"move",step.x()*mc.m_91268_().m_85443_()/gw,step.y()*mc.m_91268_().m_85444_()/gh);
                case "moveBy" -> {
                    var state=(Map<?,?>)invoke(mc,"state");
                    invoke(mc,"move",((Number)state.get("x")).doubleValue()+step.x(),((Number)state.get("y")).doubleValue()+step.y());
                }
                case "text" -> invoke(mc,"text",step.text());
                case "scroll" -> invoke(mc,"scroll",step.x(),step.y());
                default -> throw fail("bad_input_action");
            }
        }
        void walk(){
            var player=game.player;
            double dx=tx-player.m_20185_(),dz=tz-player.m_20189_();
            double d=Math.hypot(dx,dz);
            if(d<=tolerance||ticks-start>=max||still>=16||Math.abs(player.m_20186_()-ty)>1.25){
                if(sent)forward.send(mc,0);
                complete(Math.abs(player.m_20186_()-ty)>1.25?"height_changed":d<=tolerance?"arrived":still>=16?"blocked":"tick_limit");
                return;
            }
            still=distance-d<0.001?still+1:0;distance=d;
            if(!sent){game.sending();sent=true;forward.send(mc,1);}
            player.m_146922_((float)Math.toDegrees(Math.atan2(-dx,dz)));
        }
        void clear(){
            try{invoke(mc,"clear");}catch(RuntimeException ignored){}
            KeyMapping.m_90847_();
        }
        void abort(String reason){
            if(done.isDone())return;
            if(sent)clear();
            complete(reason);
        }
        void complete(String reason){
            if(active==this)active=null;
            done.complete(obj("sent",sent,"reason",reason,"completed",reason.equals("finished")||reason.equals("arrived"),
                "ticks",ticks-start,"actions",cursor,"source","client.virtual"));
        }
    }
}
