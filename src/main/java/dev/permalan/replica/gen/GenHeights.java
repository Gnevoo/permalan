// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica.gen;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Minecraft does not save the worldgen heightmaps of unfinished chunks: after an unload they are computed again from
 * blocks that may already include the neighbours' trees, and ores and grass move. Here the first version of each one,
 * always computed from the blocks, lasts until all nine decorations that can read it are done. Generation then depends
 * only on the seed and on the order. Both computers forget them at the same point of that order.
 */
public final class GenHeights {
    private static final Heightmap.Types SURFACE = Heightmap.Types.WORLD_SURFACE_WG;
    private static final Heightmap.Types FLOOR = Heightmap.Types.OCEAN_FLOOR_WG;

    private static final class Entry {
        long[] surface, floor;
        int uses;
    }

    private final Map<Object, Map<Long, Entry>> maps = new HashMap<>();

    synchronized void pin(WorldGenLevel level, int cx, int cz) {
        Map<Long, Entry> map = maps.computeIfAbsent(level.getLevel().dimension(), k -> new HashMap<>());
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) {
                ChunkAccess c = level.getChunk(cx + dx, cz + dz);
                long key = ((long) (cx + dx) << 32) | ((cz + dz) & 0xffffffffL);
                Entry e = map.get(key);
                if (e == null) {
                    Heightmap.primeHeightmaps(c, EnumSet.of(SURFACE, FLOOR));
                    e = new Entry();
                    e.surface = c.getOrCreateHeightmapUnprimed(SURFACE).getRawData().clone();
                    e.floor = c.getOrCreateHeightmapUnprimed(FLOOR).getRawData().clone();
                    map.put(key, e);
                } else {
                    c.setHeightmap(SURFACE, e.surface);
                    c.setHeightmap(FLOOR, e.floor);
                }
                if (++e.uses == 9) map.remove(key);
            }
    }

    public synchronized void clear() {
        maps.clear();
    }
}
