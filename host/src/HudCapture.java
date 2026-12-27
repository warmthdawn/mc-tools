package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.event.RenderTooltipEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import static dev.mcbench.Wire.*;

// A single outstanding read can arm the NEXT full render tick. No recording,
// background screenshots, cached previous frame, overlay replay or GUI clicks.
@Mod.EventBusSubscriber(modid="mcbench",value=Dist.CLIENT,bus=Mod.EventBusSubscriber.Bus.FORGE)
public final class HudCapture {
    private static final AtomicReference<HudCapture> pending=new AtomicReference<>();
    private static long serial;
    private final CompletableFuture<JsonObject> reply=new CompletableFuture<>();
    private final GameSession session;
    private final BlockPos expected;
    private final String expectedId;
    private final PointTarget point;
    private final boolean image;
    private final String since;
    private Thread owner;
    private HudTrace trace;
    private Object graphics;

    private HudCapture(GameSession s,ServerViews.Pin pinned,PointTarget point,boolean image,String since) {
        this.since=since;
        this.session=s;this.point=point;this.image=image;
        this.expected=pinned==null?null:pinned.pos();
        this.expectedId=pinned==null?null:pinned.id();
    }
    // Runs from the wire worker. No waiting on either game thread.
    static JsonObject request(GameSession s,JsonObject a,boolean image) {
        var pinned=a.has("ref")?s.service(p->s.views.resolve(a)):null;
        var point=a.has("point")?PointTarget.parse(a):null;
        var capture=new HudCapture(s,pinned,point,image,image?ClientUI.since(a):null);
        if (!pending.compareAndSet(null,capture)) throw fail("hud_busy");
        try {
            var result=capture.reply.get(4,TimeUnit.SECONDS);
            // Revalidate world and pinned object after the asynchronous boundary.
            s.service(p->{if (pinned!=null) s.views.resolve(a);return true;});
            return result;
        } catch (TimeoutException e) {throw fail("no_render_frame");}
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();throw fail("capture_cancelled");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Fault f) throw f;
            throw fail("capture_failed");
        } finally {pending.compareAndSet(capture,null);}
    }
    private void checkWorld() {
        session.requireClient();
        if (session.mc.f_91080_!=null) throw fail("screen_busy");
        if (session.mc.m_91265_()!=null) throw fail("overlay_busy");
    }
    private static HudCapture active() {
        var r=pending.get();
        return r!=null && r.owner==Thread.currentThread() && r.trace!=null && !r.reply.isDone()?r:null;
    }
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public static void start(TickEvent.RenderTickEvent event) {
        if (event.phase!=TickEvent.Phase.START) return;
        var r=pending.get();
        if (r==null || r.reply.isDone()) return;
        try {
            r.checkWorld();
            r.owner=Thread.currentThread();
            r.trace=new HudTrace();
            r.graphics=null;
        } catch (RuntimeException e) {r.reply.completeExceptionally(e);}
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public static void before(RenderGuiOverlayEvent.Pre event) {
        var r=active();
        if (r==null) return;
        r.graphics=event.getGuiGraphics();
        r.trace.begin(event.getOverlay().id().toString());
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public static void gather(RenderTooltipEvent.GatherComponents event) {
        var r=active();
        if (r==null || r.graphics==null) return;
        if (!r.trace.accepting()) {r.trace.partial();return;}
        try {
            var lines=new ArrayList<String>();
            int nonText=0;
            var entries=event.getTooltipElements();
            for (int i=0;i<Math.min(32,entries.size());i++) {
                var text=entries.get(i).left();
                if (text.isPresent()) lines.add(text.get().getString());
                else nonText++;
            }
            r.trace.tooltip(lines,nonText,entries.size()>32);
        } catch (RuntimeException | LinkageError e) {r.trace.partial();}
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public static void color(RenderTooltipEvent.Color event) {
        var r=active();
        if (r!=null && r.graphics==event.getGraphics()) r.trace.color(event.getX(),event.getY());
    }
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public static void after(RenderGuiOverlayEvent.Post event) {
        var r=active();
        if (r==null) return;
        if (r.graphics==event.getGuiGraphics()) r.trace.close(event.getOverlay().id().toString());
        r.graphics=null;
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public static void finish(TickEvent.RenderTickEvent event) {
        if (event.phase!=TickEvent.Phase.END) return;
        var r=active();
        if (r==null) return;
        try {r.reply.complete(r.snapshot());}
        catch (RuntimeException | LinkageError e) {r.reply.completeExceptionally(e);}
        finally {r.trace=null;r.graphics=null;r.owner=null;}
    }
    private JsonObject snapshot() {
        checkWorld();
        var mc=session.mc;
        JsonObject hit=null;
        if (mc.f_91077_ instanceof BlockHitResult ray && ray.m_6662_()==HitResult.Type.BLOCK) {
            var pos=ray.m_82425_();
            if (expected!=null && !expected.equals(pos)) throw fail("wrong_target");
            if (expectedId!=null) session.localState(pos,expectedId);
            var observed=PointTarget.read(ray);
            if (point!=null) point.require(observed);
            hit=observed.json();
            hit.add("pos",JSON.toJsonTree(new int[]{pos.m_123341_(),pos.m_123342_(),pos.m_123343_()}));
        } else if (expected!=null) throw fail("wrong_target");
        var player=session.player;
        String frame="h"+(++serial);
        var win=mc.m_91268_();
        int width=win.m_85445_(),height=win.m_85446_();
        if (width<1 || height<1) throw fail("no_render_frame");
        var out=trace.result();
        out.addProperty("source","game");out.addProperty("side","client");out.addProperty("frame",frame);
        out.addProperty("guiWidth",width);out.addProperty("guiHeight",height);
        out.addProperty("hidden",mc.f_91066_.f_92062_);
        out.add("hit",hit);
        out.add("extensions",HudReaders.sample());
        out.add("context",obj("sneaking",player.m_6144_(),
            "main",CoreSurface.stack(player.m_21205_()).id(),"off",CoreSurface.stack(player.m_21206_()).id()));
        if (image) out.add("image",session.ui.picture(frame,width,height,since));
        return out;
    }
}
