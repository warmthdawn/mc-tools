package dev.mcbench;
// Does not create a ticket, instantiate a BE or query a capability during a scan.
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.NumericTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.registries.ForgeRegistries;

final class WorldSurface {
    record Chunk(int x, int z) {}
    record Cell(int x, int y, int z, String id, boolean hasBlockEntity, String liveType) {}
    record Page(String dimension, long tick, int volume, int scanned, int matches,
                Set<Chunk> skipped, List<Cell> rows, Integer nextOffset) {}

    static Page scan(ServerLevel level, BlockPos center, int rx, int ry, int rz,
                     String exactId, Boolean requireBE, int limit, int offset) {
        if (rx < 0 || ry < 0 || rz < 0 || rx > 2047 || ry > 2047 || rz > 2047
                || limit < 1 || limit > 128 || offset < 0 || offset > 4096)
            throw new IllegalArgumentException("invalid_bounds");
        long volume = (2L*rx+1)*(2L*ry+1)*(2L*rz+1);
        if (volume > 4096) throw new IllegalArgumentException("scan_too_large");
        int cx = center.m_123341_(), cy = center.m_123342_(), cz = center.m_123343_();
        if (!level.m_46739_(center) || !level.m_46739_(new BlockPos(cx-rx,cy-ry,cz-rz))
                || !level.m_46739_(new BlockPos(cx+rx,cy+ry,cz+rz)))
            throw new IllegalArgumentException("outside_world");
        var rows = new ArrayList<Cell>();
        var missing = new LinkedHashSet<Chunk>();
        int scanned = 0, matches = 0;
        for (int y=cy-ry; y<=cy+ry; y++) for (int z=cz-rz; z<=cz+rz; z++) {
            for (int x=cx-rx; x<=cx+rx; x++) {
                LevelChunk chunk = level.m_7726_().m_7131_(x >> 4, z >> 4); // getChunkNow
                if (chunk == null) { missing.add(new Chunk(x >> 4, z >> 4)); continue; }
                scanned++;
                var pos = new BlockPos(x,y,z);
                var state = chunk.m_8055_(pos);
                boolean hasBE = state.m_155947_();
                if (state.m_60795_() || (requireBE!=null && requireBE!=hasBE)) continue;
                String id = Objects.requireNonNull(ForgeRegistries.BLOCKS.getKey(state.m_60734_())).toString();
                if (exactId != null && !id.equals(exactId)) continue;
                if (matches++ < offset || rows.size() == limit) continue;
                // getBlockEntity(pos,CHECK) can consume pending NBT on 1.20.1.
                // Prefer lookup of an already live BE in the chunk map.
                var be = hasBE ? chunk.m_62954_().get(pos) : null;
                var type = be == null || be.m_58901_() ? null
                    : Objects.requireNonNull(ForgeRegistries.BLOCK_ENTITY_TYPES.getKey(be.m_58903_())).toString();
                rows.add(new Cell(x,y,z,id,hasBE,type));
            }
        }
        int end = offset + rows.size();
        return new Page(level.m_46472_().m_135782_().toString(), level.m_46467_(), (int)volume,
            scanned, matches, Set.copyOf(missing), List.copyOf(rows), end < matches ? end : null);
    }

    // Re-resolve the live object whenever using a pinned handle.
    static BlockEntity checked(ServerLevel level, BlockPos pos, BlockEntity pinned) {
        var c = level.m_7726_().m_7131_(pos.m_123341_() >> 4, pos.m_123343_() >> 4);
        if (c == null) throw new IllegalStateException("unloaded");
        var current = c.m_62954_().get(pos);
        if (current == null || current != pinned || current.m_58901_() || current.m_58904_() != level)
            throw new IllegalStateException("stale_ref");
        return current;
    }

    static <T extends Comparable<T>> String property(BlockState state, Property<T> key) {
        return key.m_6940_(state.m_61143_(key));
    }

    static Map<String,String> state(BlockState state) {
        var out = new HashMap<String,String>();
        for (var k : state.m_61147_()) out.put(k.m_61708_(), property(state,k));
        return Map.copyOf(out);
    }

    // Explicit opt-in only. saveWithoutMetadata can still serialize the entire BE.
    // Restrict the return to the requested top-level numbers. No NBT mutation.
    static Map<String,String> numbers(BlockEntity be, List<String> keys) {
        if (keys.isEmpty() || keys.size() > 8) throw new IllegalArgumentException("bad_keys");
        var nbt = Platform.blockData(be);
        var out = new HashMap<String,String>();
        for (String k : keys) {
            if (!(nbt.m_128423_(k) instanceof NumericTag n))
                throw new UnsupportedOperationException("not_a_saved_number: " + k);
            out.put(k, n.m_8103_().toString());
        }
        return Map.copyOf(out);
    }

    static void preflight(BlockEntity be) {
        if (be.m_58901_()) throw new IllegalStateException("stale_ref");
        // RandomizableContainerBlockEntity.getItem may unpack a loot table.
        if (be instanceof RandomizableContainerBlockEntity && Platform.blockData(be).m_128441_("LootTable"))
            throw new IllegalStateException("deferred_loot");
    }

    record Slot(int index, CoreSurface.Stack stack) {}
    static List<Slot> container(BlockEntity be, List<Integer> requested) {
        if (!(be instanceof Container c)) throw new UnsupportedOperationException("no_container");
        if (requested.isEmpty() || requested.size() > 64) throw new IllegalArgumentException("bad_slots");
        preflight(be);
        var result = new ArrayList<Slot>();
        for (int i : requested) {
            Objects.checkIndex(i, c.m_6643_());
            result.add(new Slot(i, CoreSurface.stack(c.m_8020_(i))));
        }
        return List.copyOf(result);
    }

    // Meaningful for WorldlyContainer only. No general handler-to-container mapping.
    static int[] faceSlots(WorldlyContainer inventory, Direction face) {
        return inventory.m_7071_(Objects.requireNonNull(face)).clone();
    }
}
