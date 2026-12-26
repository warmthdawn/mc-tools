package dev.mcbench;

import com.google.gson.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;
import static dev.mcbench.Wire.*;

// Owned by one integrated server session. No game instances returned to JS.
final class ServerViews {
    final ServerLevel level;
    record Pin(String ref,BlockPos pos,LevelChunk chunk,BlockEntity be,String id) {}
    private final Map<String,Pin> pins=new LinkedHashMap<>();
    private final Map<BlockPos,Pin> positions=new HashMap<>();
    private final Map<String,BlockReaders.Entry> extra=BlockReaders.snapshot();
    private final String epoch=UUID.randomUUID().toString().substring(0,12);
    private long sequence;
    ServerViews(ServerLevel level) {this.level=level;}
    private static int[] xyz(BlockPos p) {return new int[]{p.m_123341_(),p.m_123342_(),p.m_123343_()};}
    private static BlockPos pos(JsonElement v) {
        if (v==null || !v.isJsonArray() || v.getAsJsonArray().size()!=3) throw fail("bad_position");
        var a=v.getAsJsonArray();
        return new BlockPos(num(a.get(0)),num(a.get(1)),num(a.get(2)));
    }
    String existing(BlockEntity be) {
        var p=positions.get(be.m_58899_());
        return p!=null && p.be()==be && !be.m_58901_()?p.ref():null;
    }
    Pin pin(BlockPos p) {
        if (!level.m_46739_(p)) throw fail("outside_world");
        var chunk=level.m_7726_().m_7131_(p.m_123341_()>>4,p.m_123343_()>>4);
        if (chunk==null) throw fail("unloaded");
        var state=chunk.m_8055_(p);
        if (state.m_60795_()) throw fail("empty_cell");
        var be=chunk.m_62954_().get(p);
        if (be!=null && be.m_58901_()) be=null;
        String id=Objects.requireNonNull(ForgeRegistries.BLOCKS.getKey(state.m_60734_())).toString();
        var old=positions.get(p);
        if (old!=null && old.chunk()==chunk && old.be()==be && old.id().equals(id)) return old;
        if (old!=null) pins.remove(old.ref());
        if (pins.size()>=2048) {
            var oldest=pins.keySet().iterator().next();
            positions.remove(pins.remove(oldest).pos());
        }
        var current=new Pin("b"+epoch+"."+(++sequence),p,chunk,be,id);
        positions.put(p,current);pins.put(current.ref(),current);
        return current;
    }
    Pin resolve(JsonObject a) {
        if (!a.has("ref")) return pin(pos(a.get("pos")));
        var known=pins.get(str(a,"ref"));
        if (known==null || (a.has("pos")&&!known.pos().equals(pos(a.get("pos")))) || pin(known.pos())!=known)
            throw fail("stale_ref");
        return known;
    }
    JsonObject meta() {
        return obj("source","game","side","server","dimension",level.m_46472_().m_135782_().toString(),
            "tick",level.m_46467_());
    }
    JsonObject describe(BlockPos pos) {
        var p=pin(pos);
        var state=p.chunk().m_8055_(pos);
        var type=p.be()==null?null:Objects.toString(ForgeRegistries.BLOCK_ENTITY_TYPES.getKey(p.be().m_58903_()),null);
        var out=meta();
        out.addProperty("id",p.id()); out.addProperty("ref",p.ref()); out.add("pos",JSON.toJsonTree(xyz(pos)));
        out.addProperty("hasBlockEntity",state.m_155947_());out.addProperty("liveType",type);
        out.add("state",JSON.toJsonTree(WorldSurface.state(state)));
        return out;
    }
    static void fields(JsonObject o,String... allowed) {
        if (!Set.of(allowed).containsAll(o.keySet())) throw fail("bad_request");
    }
    private JsonObject blocks(JsonObject a) {
        fields(a,"center","radius","where","limit","offset");
        var c=pos(a.get("center"));
        var r=a.get("radius");
        int[] radii=r.isJsonArray()?xyz(pos(r)):new int[]{num(r),num(r),num(r)};
        var filter=a.has("where")?a.getAsJsonObject("where"):new JsonObject();
        fields(filter,"id","hasBlockEntity");
        if (filter.has("hasBlockEntity") && !filter.getAsJsonPrimitive("hasBlockEntity").isBoolean()) throw fail("bad_filter");
        var page=WorldSurface.scan(level,c,radii[0],radii[1],radii[2],
            filter.has("id")?str(filter,"id"):null,
            filter.has("hasBlockEntity")?filter.get("hasBlockEntity").getAsBoolean():null,
            a.has("limit")?num(a.get("limit")):32,a.has("offset")?num(a.get("offset")):0);
        var out=meta();
        out.add("coverage",obj("scanned",page.scanned(),"volume",page.volume(),"complete",page.scanned()==page.volume(),
            "skippedChunks",page.skipped().stream().map(k->new int[]{k.x(),k.z()}).toList()));
        out.addProperty("matches",page.matches());out.add("nextOffset",JSON.toJsonTree(page.nextOffset()));
        var rows=new JsonArray();
        for (var cell:page.rows()) {
            var p=pin(new BlockPos(cell.x(),cell.y(),cell.z()));
            rows.add(obj("id",p.id(),"ref",p.ref(),"pos",xyz(p.pos()),
                "hasBlockEntity",cell.hasBlockEntity(),"liveType",cell.liveType()));
        }
        out.add("rows",rows);
        return out;
    }
    private static Direction face(JsonObject q) {
        String name=str(q,"face");
        if ("unsided".equals(name)) return null;
        try {return Direction.valueOf(name.toUpperCase(Locale.ROOT));}
        catch (IllegalArgumentException e) {throw fail("bad_face");}
    }
    private static JsonObject slots(int size,JsonObject q,java.util.function.IntFunction<ItemStack> get) {
        var indices=new LinkedHashSet<Integer>();
        if (q.has("slots")) {
            var selected=q.getAsJsonArray("slots");
            if (selected.size()<1 || selected.size()>64) throw fail("bad_slots");
            for (var index:selected) {
                int i=num(index);
                if (i<0 || i>=size || !indices.add(i)) throw fail("bad_slot");
            }
        } else for (int i=0;i<Math.min(64,size);i++) indices.add(i);
        var rows=new JsonArray();
        for (int i:indices) {
            var v=CoreSurface.stack(get.apply(i));
            rows.add(obj("index",i,"item",v.id(),"count",v.count()));
        }
        return obj("status","ok","slots",rows,"total",size,"truncated",!q.has("slots") && size>64);
    }
    private static final List<String> READERS=List.of("container","be:nbt","forge:items","forge:fluids","forge:energy");
    private static final Map<String,List<String>> SIMULATION=Map.of(
        "forge:items",List.of("insert","extract"),"forge:fluids",List.of("fill","drain"),
        "forge:energy",List.of("receive","extract"));
    private JsonObject providers() {
        var out=meta();
        var rows=new JsonArray();
        for (var kind:READERS) rows.add(obj("from",kind,"sided",kind.startsWith("forge:"),
            "options",kind.equals("container") || kind.equals("forge:items")?List.of("slots"):
                kind.equals("be:nbt")?List.of("keys"):List.of(),
            "simulate",SIMULATION.getOrDefault(kind,List.of()),"execute",List.of()));
        extra.forEach((kind,reader)->rows.add(obj("from",kind,"sided",reader.sided(),
            "options",List.of(),"simulate",List.of(),"execute",List.of())));
        out.add("providers",rows);out.addProperty("allowControl",false);
        return out;
    }
    private JsonObject read(Pin p,JsonObject q) {
        var kind=str(q,"from");var be=p.be();
        var extension=extra.get(kind);
        if (extension==null && !READERS.contains(kind)) return obj("status","unsupported");
        if (be==null) return obj("status",p.chunk().m_8055_(p.pos()).m_155947_()?"not_ready":"no_be");
        WorldSurface.preflight(be);
        if (extension!=null) {
            if (extension.sided()) fields(q,"from","face");
            else fields(q,"from");
            var result=BlockReaders.read(extension,be,extension.sided()?face(q):null);
            if (be.m_58901_() || pin(p.pos())!=p) throw fail("stale_ref");
            return result;
        }
        return switch(kind) {
            case "container" -> {
                fields(q,"from","slots");
                yield be instanceof Container c?slots(c.m_6643_(),q,c::m_8020_):obj("status","absent");
            }
            case "be:nbt" -> {
                fields(q,"from","keys");
                var keys=new ArrayList<String>();
                for (var k:q.getAsJsonArray("keys")) {
                    if (!k.getAsString().matches("[A-Za-z0-9_]{1,64}") || keys.size()>=8) throw fail("bad_keys");
                    keys.add(k.getAsString());
                }
                if (keys.isEmpty()) throw fail("bad_keys");
                yield obj("status","ok","data",WorldSurface.numbers(be,keys));
            }
            case "forge:items" -> {
                fields(q,"from","face","slots");
                yield CapsSurface.access(be,ForgeCapabilities.ITEM_HANDLER,face(q),h->slots(h.getSlots(),q,h::getStackInSlot));
            }
            case "forge:energy" -> {
                fields(q,"from","face");
                var e=CapsSurface.energy(be,face(q));
                yield obj("status","ok","stored",e.stored(),"capacity",e.capacity(),"unit","FE");
            }
            case "forge:fluids" -> {
                fields(q,"from","face");
                yield CapsSurface.access(be,ForgeCapabilities.FLUID_HANDLER,face(q),h->{
                    if (h.getTanks()>64) throw fail("too_many_tanks");
                    var tanks=new JsonArray();
                    for (int i=0;i<h.getTanks();i++) {
                        var fluid=h.getFluidInTank(i);
                        var key=fluid.isEmpty()?null:Objects.toString(ForgeRegistries.FLUIDS.getKey(fluid.getFluid()),null);
                        tanks.add(obj("index",i,"fluid",key,"amount",fluid.getAmount(),"capacity",h.getTankCapacity(i)));
                    }
                    return obj("status","ok","tanks",tanks);
                });
            }
            default -> throw fail("unsupported");
        };
    }
    private JsonObject inspect(Pin p,JsonObject selection) {
        if (selection.size()==0 || selection.size()>8) throw fail("bad_select");
        var data=describe(p.pos());var views=new JsonObject();
        for (var entry:selection.entrySet()) {
            if (!entry.getKey().matches("[A-Za-z][A-Za-z0-9_]{0,31}")) throw fail("bad_select");
            var q=entry.getValue().getAsJsonObject();
            JsonObject value;
            try {value=read(p,q);}
            catch (Fault e) {throw e;}
            catch (UnsupportedOperationException e) {value=obj("status","unsupported_field");}
            catch (RuntimeException e) {
                String status=e.getMessage();
                value=obj("status","absent".equals(status)||"deferred_loot".equals(status)?status:"reader_error");
            }
            value.addProperty("from",str(q,"from"));
            if (q.has("face")) value.addProperty("face",str(q,"face"));
            views.add(entry.getKey(),value);
        }
        data.add("views",views);return data;
    }
    private JsonObject batch(JsonObject a) {
        var refs=a.getAsJsonArray("refs");
        if (refs.size()==0 || refs.size()>16) throw fail("bad_batch");
        var visited=new HashSet<String>();var rows=new JsonArray();var out=meta();
        for (var ref:refs) {
            if (!visited.add(ref.getAsString())) throw fail("bad_batch");
            try {rows.add(inspect(resolve(obj("ref",ref)),a.getAsJsonObject("select")));}
            catch (Fault e) {rows.add(obj("ref",ref,"error",e.getMessage()));}
        }
        out.add("rows",rows);return out;
    }
    private JsonObject simulate(Pin p,JsonObject q) {
        if (p.be()==null) throw fail("unavailable");
        try {return trySimulation(p,q);}
        catch (IllegalStateException e) {
            String code=e.getMessage();
            if ("absent".equals(code)) throw fail("absent");
            if ("deferred_loot".equals(code)) throw fail("unavailable");
            if ("stale_cap".equals(code)) throw fail("stale_cap");
            throw fail("handler_error");
        }
    }
    private JsonObject trySimulation(Pin p,JsonObject q) {
        String kind=str(q,"from"),action=str(q,"action");
        if (!SIMULATION.getOrDefault(kind,List.of()).contains(action)) throw fail("unsupported");
        var out=describe(p.pos());
        out.addProperty("from",kind);out.addProperty("face",str(q,"face"));
        out.addProperty("action",action);out.addProperty("status","simulated");
        if (!kind.equals("forge:items")) {
            int n=num(q.get("amount"));
            if (n<1 || n>1000000) throw fail("bad_amount");
            int moved;
            if (kind.equals("forge:energy")) {
                fields(q,"from","face","action","amount");
                moved=CapsSurface.access(p.be(),ForgeCapabilities.ENERGY,face(q),h->CapsSurface.simulateEnergy(h,action,n));
                out.addProperty("unit","FE");
            } else {
                fields(q,"from","face","action","amount","fluid");
                var key=ResourceLocation.m_135820_(str(q,"fluid"));
                if (key==null || !ForgeRegistries.FLUIDS.containsKey(key)) throw fail("unknown_fluid");
                var offered=new FluidStack(Objects.requireNonNull(ForgeRegistries.FLUIDS.getValue(key)),n);
                if (offered.isEmpty()) throw fail("unknown_fluid");
                moved=CapsSurface.access(p.be(),ForgeCapabilities.FLUID_HANDLER,face(q),h->
                    action.equals("fill")?CapsSurface.simulateFill(h,offered):CapsSurface.simulateDrain(h,offered));
                out.addProperty("fluid",key.toString()); out.addProperty("unit","mB");
            }
            if (moved<0 || moved>n) throw fail("invalid_transfer");
            out.addProperty("requested",n);out.addProperty("possible",moved);
            return out;
        }
        int index=num(q.get("slot"));
        return CapsSurface.access(p.be(),ForgeCapabilities.ITEM_HANDLER,face(q),h->{
            if (index<0 || index>=h.getSlots()) throw fail("bad_slot");
            if (action.equals("insert")) {
                fields(q,"from","face","action","slot","stack");
                var stack=q.getAsJsonObject("stack");fields(stack,"item","count");
                var key=ResourceLocation.m_135820_(str(stack,"item"));
                if (key==null || !ForgeRegistries.ITEMS.containsKey(key)) throw fail("unknown_item");
                int n=num(stack.get("count"));
                if (n<1 || n>64) throw fail("bad_count");
                var offered=new ItemStack(Objects.requireNonNull(ForgeRegistries.ITEMS.getValue(key)),n);
                var transfer=CapsSurface.simulateInsert(h,index,offered);
                out.addProperty("accepted",transfer.accepted());out.addProperty("remainder",transfer.remainder().count());
            } else if (action.equals("extract")) {
                fields(q,"from","face","action","slot","count");
                int n=num(q.get("count"));
                if (n<1 || n>64) throw fail("bad_count");
                var v=CapsSurface.simulateExtract(h,index,n);
                out.addProperty("item",v.id());out.addProperty("count",v.count());
            } else throw fail("unsupported");
            return out;
        });
    }
    private JsonObject recipe(JsonObject a) {
        fields(a,"id");
        var rows=new JsonArray();int unknown=0;
        String id=str(a,"id");
        var server=level.m_7654_();
        if (CoreSurface.has(server,id)) {
            try {
                var c=CoreSurface.cooking(server,id);var v=c.declaredResult();
                rows.add(obj("id",c.recipe().id(),"type",c.recipe().type(),"duration",c.duration(),
                    "outputs",List.of(obj("item",v.id(),"count",v.count()))));
            } catch (UnsupportedOperationException e) {unknown=1;}
        }
        return obj("source","server.recipeManager","generation",null,"unsupported",unknown,"more",false,"rows",rows);
    }
    JsonObject call(String op,JsonObject a) {
        return switch (op) {
            case "block.read" -> describe(resolve(a).pos());
            case "block.inspect" -> inspect(resolve(a),a.getAsJsonObject("select"));
            case "block.simulate" -> simulate(resolve(a),a.getAsJsonObject("request"));
            case "world.blocks" -> blocks(a);
            case "world.providers" -> providers();
            case "world.inspect" -> batch(a);
            case "recipes.find" -> recipe(a);
            case "runtime.find" -> {
                var result=RuntimeSearch.find(level.m_9598_(),level.m_7465_(),a);
                result.addProperty("source", "recipe".equals(str(a,"kind"))?"server.recipeManager":"server.registry");
                yield result;
            }
            default -> throw fail("unsupported");
        };
    }
}
