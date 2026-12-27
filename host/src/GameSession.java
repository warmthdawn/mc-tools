package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraftforge.registries.ForgeRegistries;
import static dev.mcbench.Wire.*;

// Only the I/O worker waits. Each request touches live objects on their owning thread.
final class GameSession implements Wire.Session {
    final Minecraft mc;
    final IntegratedServer server;
    final LocalPlayer player;
    private final ClientLevel world;
    private final UUID uuid;
    private final ServerPlayer owner;
    final ServerViews views;
    final ClientUI ui;
    final MenuActions menu;
    private volatile boolean sent;
    private String operation;
    private volatile boolean closed;
    private final long generation=Controls.changes.get();
    static final List<String> OPERATIONS=List.of(
        "session.describe","observe","player.turn","player.attack","player.respawn","player.read","player.select","player.lookAt","player.inventory","player.use",
        "player.lookAtPoint","player.usePoint","hud.read","hud.capture","block.surface",
        "screen.read","screen.capture","screen.click","screen.clickAt","screen.drag","screen.scroll","screen.type",
        "screen.key","screen.close","menu.read","menu.click","block.read","block.inspect","block.simulate",
        "world.providers","world.blocks","world.inspect","recipes.find","runtime.find","player.stack");

    boolean expired() {
        return closed || generation!=Controls.changes.get() || on(mc,()->mc.m_91092_()!=server || mc.f_91074_!=player || mc.f_91073_!=world);
    }
    private static List<String> operations(){
        var all=new ArrayList<>(OPERATIONS);
        all.addAll(ClientQueries.OPS);
        if(VirtualInput.enabled())all.addAll(VirtualInput.OPS);
        else all.add("input.state");
        all.addAll(GameQueries.SERVER);
        all.addAll(Events.OPS);
        all.addAll(Controls.OPS);
        all.addAll(Scripts.operations());
        for(var key:Candidates.SERVER)if(!all.contains(key))all.add(key);
        all.add("control.resources");
        all.addAll(Scene.OPS);
        ProjectPlugins.operations(all,true);
        return all;
    }
    private record Connection(IntegratedServer server,LocalPlayer player,ClientLevel world,UUID uuid) {}
    GameSession(Minecraft mc) {
        this.mc=mc;
        var c=on(mc,()->{
            if (mc.m_91092_()==null || mc.f_91074_==null || mc.f_91073_==null) throw fail("no_local_world");
            return new Connection(mc.m_91092_(),mc.f_91074_,mc.f_91073_,mc.f_91074_.m_20148_());
        });
        server=c.server(); player=c.player(); world=c.world(); uuid=c.uuid();
        owner=on(server,this::localPlayer);
        views=on(server,()->new ServerViews(owner.m_284548_()));
        ui=new ClientUI(this);
        menu=new MenuActions(this);
    }
    private ServerPlayer localPlayer() {
        if (server.m_6992_() || server.m_6846_().m_11314_().size()!=1) throw fail("not_private_singleplayer");
        var p=server.m_6846_().m_11259_(uuid);
        if (p==null) throw fail("player_gone");
        return p;
    }
    private <T> T on(Executor executor,Supplier<T> action) {
        if (closed) throw fail("session_closed");
        var result=new CompletableFuture<T>();
        executor.execute(()->{
            if (closed || result.isDone()) return;
            try {result.complete(action.get());} catch (Throwable e) {result.completeExceptionally(e);}
        });
        try {return result.get(4,TimeUnit.SECONDS);}
        catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException r) throw r;
            throw new IllegalStateException("thread_error");
        } catch (InterruptedException|TimeoutException e) {
            closed=true; result.cancel(false);
            throw new Fault("thread_timeout",sent);
        }
    }
    void requireClient() {
        if (server.m_6992_()) throw fail("not_private_singleplayer");
        if (closed || mc.m_91092_()!=server || mc.f_91074_!=player || mc.f_91073_!=world || mc.f_91072_==null)
            throw fail("world_changed");
    }
    <T> T client(Supplier<T> action) {
        return on(mc,()->{requireClient();return action.get();});
    }
    <T> T service(java.util.function.Function<ServerPlayer,T> action) {
        return on(server,()->{
            var p=localPlayer();
            if (p!=owner || p.m_284548_()!=views.level) throw fail("world_changed");
            return action.apply(p);
        });
    }
    void sending() {
        if (closed) throw fail("session_closed");
        if (!mc.m_91302_() && mc.f_91067_.m_91600_()) throw fail("background_cursor_captured");
        if (mc.m_91265_()!=null) throw fail("overlay_busy");
        Events.live.add("input.sent","client","host",obj("operation",operation));
        sent=true;
    }
    private record Hit(BlockPos pos,PointTarget.Hit point,UUID entity,String entityType) {}
    private Hit hit() {
        if (mc.f_91077_ instanceof EntityHitResult e) {
            var entity=e.m_82443_();
            return new Hit(null,null,entity.m_20148_(),
                Objects.toString(ForgeRegistries.ENTITY_TYPES.getKey(entity.m_6095_()),null));
        }
        if (!(mc.f_91077_ instanceof BlockHitResult b) || b.m_6662_()!=HitResult.Type.BLOCK) return null;
        return new Hit(b.m_82425_(),PointTarget.read(b),null,null);
    }
    private JsonObject observe() {
        // The scene comes from one client thread snapshot. Ask the server only for a checked handle.
        var out=client(()->{
            var h=hit();
            var result=obj("source","client.crosshair","side","client","screen",ui.read(),"player",playerState(),
                "focus",obj("active",mc.m_91302_(),"mouseGrabbed",mc.f_91067_.m_91600_(),
                    "overlay",mc.m_91265_()!=null,"paused",mc.m_91104_()),"target",null,"entity",null);
            if(h!=null && h.entity()!=null)result.add("entity",obj("uuid",h.entity().toString(),"type",h.entityType()));
            else if(h!=null){
                var pos=h.pos();
                var state=world.m_8055_(pos);
                var target=h.point().json();
                target.add("pos",JSON.toJsonTree(new int[]{pos.m_123341_(),pos.m_123342_(),pos.m_123343_()}));
                target.addProperty("id",Objects.toString(ForgeRegistries.BLOCKS.getKey(state.m_60734_()),null));
                result.add("target",target);
            }
            return result;
        });
        if(!out.get("target").isJsonNull()){
            var target=out.getAsJsonObject("target");
            try{
                var pin=service(p->views.resolve(target));
                if(pin.id().equals(str(target,"id")))target.addProperty("ref",pin.ref());
                else target.addProperty("refError","target_not_synced");
            }catch(Fault fault){target.addProperty("refError",fault.getMessage());}
        }
        return out;
    }
    private JsonObject attack(JsonObject args) {
        var bound=args.has("ref")?service(p->views.resolve(args)):null;
        return client(()->{
            requireWorldInput();
            var target=mc.f_91077_;
            if(target instanceof EntityHitResult hit && bound==null){
                var mob=hit.m_82443_();
                if(args.has("uuid")&&!mob.m_20148_().toString().equals(str(args,"uuid")))throw fail("wrong_target");
                if(!PlatformClient.reach(player,mob))throw fail("out_of_reach");
                sending();
                mc.f_91072_.m_105223_(player,mob);
            }else if(target instanceof BlockHitResult block && block.m_6662_()==HitResult.Type.BLOCK && !args.has("uuid")){
                var pos=block.m_82425_();
                if(bound!=null){
                    if(!bound.pos().equals(pos))throw fail("wrong_target");
                    localState(pos,bound.id());
                }
                if(!PlatformClient.reach(player,pos))throw fail("out_of_reach");
                sending();
                mc.f_91072_.m_105269_(pos,block.m_82434_());
                mc.f_91072_.m_105276_();
            }else throw fail("wrong_target");
            player.m_6674_(InteractionHand.MAIN_HAND);
            return obj("source","client.attack","sent",true,"target",target.m_6662_().name());
        });
    }
    private JsonObject turn(JsonObject a){
        requireWorldInput();
        float yaw=a.has("yaw")?a.get("yaw").getAsFloat():player.m_146908_();
        float pitch=a.has("pitch")?a.get("pitch").getAsFloat():player.m_146909_();
        if(!Float.isFinite(yaw)||!Float.isFinite(pitch)||Math.abs(pitch)>90||Math.abs(yaw)>36000)throw fail("bad_rotation");
        sending();
        player.m_146922_(yaw);
        player.m_146926_(pitch);
        return obj("source","client.rotation","sent",true,"yaw",yaw,"pitch",pitch);
    }
    private JsonObject playerState() {
        var pos=player.m_20183_();
        var inventory=player.m_150109_();
        var hotbar=new JsonArray();
        for (int i=0;i<9;i++) {
            var stack=CoreSurface.stack(inventory.m_8020_(i));
            hotbar.add(obj("index",i,"item",stack.id(),"count",stack.count()));
        }
        var off=CoreSurface.stack(player.m_21206_());
        var row=obj("source","game","side","client","blockPos",new int[]{pos.m_123341_(),pos.m_123342_(),pos.m_123343_()},
            "selected",inventory.f_35977_,"hotbar",hotbar,"offhand",obj("item",off.id(),"count",off.count()));
        Scene.entity(player).entrySet().forEach(e->row.add(e.getKey(),e.getValue()));
        return row;
    }
    private void requireWorldInput() {
        if (mc.f_91080_!=null || player.f_36096_!=player.f_36095_) throw fail("screen_busy");
        if (!player.f_36096_.m_142621_().m_41619_()) throw fail("cursor_occupied");
        if (player.m_5833_()) throw fail("spectator");
    }
    BlockState localState(BlockPos pos,String id) {
        var chunk=world.m_7726_().m_7131_(pos.m_123341_()>>4,pos.m_123343_()>>4);
        if (chunk==null) throw fail("unloaded");
        var state=chunk.m_8055_(pos);
        if (!id.equals(Objects.toString(ForgeRegistries.BLOCKS.getKey(state.m_60734_()),null)))
            throw fail("target_not_synced");
        return state;
    }
    private JsonObject surface(JsonObject args) {
        ServerViews.fields(args,"ref","pos","face","uv");
        String face=str(args,"face");
        var pinned=service(p->views.resolve(args));
        var result=client(()->{
            var pos=pinned.pos();
            var state=localState(pos,pinned.id());
            var shape=ClipContext.Block.OUTLINE.m_7544_(state,world,pos,CollisionContext.m_82750_(player));
            var rows=SurfaceProbe.project(shape,face,args.get("uv"));
            return obj("source","game","side","client","projection","outline","ref",pinned.ref(),
                "id",pinned.id(),"state",WorldSurface.state(state),"face",face,"rows",rows);
        });
        service(p->{if (views.resolve(args)!=pinned) throw fail("stale_ref");return true;});
        return result;
    }
    private JsonObject aim(JsonObject args,PointTarget point) {
        var pos=service(p->views.resolve(args).pos());
        return client(()->{
            requireWorldInput();
            if (!PlatformClient.reach(player,pos)) throw fail("out_of_reach");
            sending();
            player.m_7618_(EntityAnchorArgument.Anchor.EYES,point==null?Vec3.m_82512_(pos):point.at(pos));
            // Never manufacture a hit. The caller waits for the normal client ray cast.
            return obj("side","client","sent",true);
        });
    }
    private JsonObject use(JsonObject args,PointTarget point) {
        var h=client(this::hit);
        String hand=args.has("hand")?str(args,"hand"):"main";
        var side=switch (hand) {
            case "main" -> InteractionHand.MAIN_HAND;
            case "off" -> InteractionHand.OFF_HAND;
            default -> throw fail("bad_hand");
        };
        if ((h==null || h.pos()==null) && args.has("ref")) throw fail("wrong_target");
        if (point!=null && (h==null || h.point()==null)) throw fail("wrong_target");
        if (point!=null) point.require(h.point());
        var bound=service(p->{
            if (h==null || h.pos()==null) return null;
            var pinned=args.has("ref")?views.resolve(args):views.pin(h.pos());
            if (!pinned.pos().equals(h.pos())) throw fail("wrong_target");
            if (point!=null && !point.state().isEmpty())
                point.requireState(WorldSurface.state(pinned.chunk().m_8055_(pinned.pos())));
            return pinned;
        });
        return client(()->{
            requireWorldInput();
            if (mc.f_91077_==null) throw fail("no_crosshair");
            var hit=mc.f_91077_;
            var current=hit();
            if (h==null ? current!=null : current==null || !Objects.equals(h.pos(),current.pos()) ||
                    !Objects.equals(h.entity(),current.entity())) throw fail("wrong_target");
            net.minecraft.world.InteractionResult result;
            if (hit.m_6662_()==HitResult.Type.BLOCK && hit instanceof BlockHitResult block) {
                if (block.m_82425_()==null || !PlatformClient.reach(player,block.m_82425_())) throw fail("out_of_reach");
                if (point!=null) {
                    point.require(current.point());
                    var state=localState(block.m_82425_(),bound.id());
                    if (!point.state().isEmpty()) point.requireState(WorldSurface.state(state));
                    var held=side==InteractionHand.MAIN_HAND?player.m_21205_():player.m_21206_();
                    point.requireHand(CoreSurface.stack(held).id(),player.m_6144_());
                    HudReaders.require(point.region(),block,side);
                } else if (!h.point().face().equals(current.point().face())) throw fail("wrong_face");
                sending();
                result=mc.f_91072_.m_233732_(player,side,block);
            } else if (hit instanceof EntityHitResult e && !args.has("ref")) {
                if (!PlatformClient.reach(player,e.m_82443_())) throw fail("out_of_reach");
                sending();
                result=mc.f_91072_.m_105230_(player,e.m_82443_(),e,side);
                if (!result.m_19077_()) result=mc.f_91072_.m_105226_(player,e.m_82443_(),side);
            } else if (hit.m_6662_()==HitResult.Type.MISS && !args.has("ref")) {
                sending();
                result=mc.f_91072_.m_233721_(player,side);
            } else throw fail("unsupported_target");
            if (result.m_19080_()) player.m_6674_(side);
            return obj("source","game","side","client","sent",true,"hand",hand,"target",bound==null?null:bound.ref(),"menu",null,
                "interaction",result.name().toLowerCase(Locale.ROOT),
                "hit",current!=null && current.point()!=null?current.point().json():null);
        });
    }
    @Override public JsonElement call(String op,JsonObject a) {
        sent=false;
        operation=op;
        try {
            // All commands, including UI input, require an unchanged private local world.
            client(()->true);
            service(p->true);
            if(op.equals("plugin.query"))return service(p->ProjectPlugins.call("query",server,a));
            if(op.equals("plugin.play"))return client(()->ProjectPlugins.call("play",mc,a));
            if(VirtualInput.OPS.contains(op))return VirtualInput.request(this,op,a);
            if(Candidates.SERVER.contains(op))return service(p->Candidates.check(server,op,a));
            if(Scripts.matches(op)){
                if(Scripts.client(op,a))return client(()->Scripts.dispatch(op,a));
                return service(p->Scripts.dispatch(op,a));
            }
            if(op.equals("control.resources"))
                return Controls.await(client(()->Controls.reload(mc.m_91391_(),"client")));
            if(Controls.OPS.contains(op))
                return Controls.await(service(p->Controls.start(server,p,op,a)));
            if(a.has("dimension")){
                if(!service(p->views.level.m_46472_().m_135782_().toString()).equals(str(a,"dimension")))throw fail("wrong_dimension");
                a.remove("dimension");
            }
            if(Scene.OPS.contains(op))return service(p->Scene.read(views.level,a,op));
            if(GameQueries.SERVER.contains(op))return service(p->GameQueries.server(server,views.level,op,a));
            if (!OPERATIONS.contains(op)) throw fail("unsupported");
            return switch (op) {
                case "session.describe" -> client(()->Workbench.capabilities(obj("source","game","protocol",VERSION,"mode","integrated",
                    "minecraft",Platform.MINECRAFT,"world",true,"virtual",VirtualInput.enabled(),"operations",operations(),"hud",HudReaders.describe(),
                    "recipeViewers",RecipeViewers.names(),"screenReaders",ScreenReaders.names(),
                    "focus",obj("active",mc.m_91302_(),"mouseGrabbed",mc.f_91067_.m_91600_(),
                        "overlay",mc.m_91265_()!=null,"pauseScreen",mc.f_91080_!=null && mc.f_91080_.m_7043_()))));
                case "observe" -> observe();
                case "player.stack" -> client(()->ClientQueries.held(mc,a));
                case "player.read" -> client(this::playerState);
                case "player.attack" -> attack(a);
                case "player.turn" -> client(()->turn(a));
                case "player.respawn" -> client(()->{
                    if(!player.m_21224_())throw fail("not_dead");
                    if(world.m_6106_().m_5466_())throw fail("hardcore");
                    sending();
                    player.m_7583_();
                    return obj("source","client.respawn","sent",true);
                });
                case "player.select" -> client(()->{
                    requireWorldInput();
                    int index=num(a.get("index"));
                    if (index<0 || index>=9) throw fail("bad_hotbar");
                    sending();
                    player.m_150109_().f_35977_=index;
                    return playerState();
                });
                case "player.lookAt" -> aim(a,null);
                case "player.lookAtPoint" -> aim(a,PointTarget.parse(a));
                case "player.inventory" -> client(()->{
                    requireWorldInput();
                    if (player.m_7500_()) throw fail("creative_inventory_unsupported");
                    sending();
                    mc.m_91152_(new InventoryScreen(player));
                    var screen=ui.read();
                    if (screen.isJsonNull() || !"minecraft:inventory".equals(str(screen.getAsJsonObject(),"type")))
                        throw uncertain();
                    return screen;
                });
                case "player.use" -> use(a,null);
                case "player.usePoint" -> use(a,PointTarget.parse(a));
                case "hud.read","hud.capture" -> HudCapture.request(this,a,op.equals("hud.capture"));
                case "block.surface" -> surface(a);
                case "screen.read" -> client(()->ui.read(a));
                case "screen.capture" -> client(()->ui.capture(a));
                case "screen.click" -> str(a,"ref").startsWith("u")?ui.clickNode(str(a,"ref")):client(()->ui.act(op,a));
                case "screen.clickAt","screen.drag","screen.scroll","screen.type","screen.key","screen.close" ->
                    client(()->ui.act(op,a));
                case "menu.read" -> menu.read();
                case "menu.click" -> menu.click(a);
                case "recipes.find" -> client(()->RecipeViewers.find(world.m_9598_(),a));
                case "block.read","block.inspect","block.simulate","world.providers","world.blocks","world.inspect",
                     "runtime.find" -> service(p->views.call(op,a));
                default -> throw fail("unsupported");
            };
        } catch (RuntimeException e) {
            if (sent) throw uncertain();
            if (e instanceof Fault f) throw f;
            throw new Fault("driver_"+e.getClass().getSimpleName(),false);
        }
    }
}
