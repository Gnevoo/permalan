// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica.gen;

import dev.permalan.PermaLan;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;

/** World generation of the servers that record it (the host) or repeat it (the successor's shadow world). */
public final class GenHooks {
    public interface Listener {
        /** Null: this chunk is of no interest. {@link GenTrace.Expected#NONE}: record it. */
        GenTrace.Expected begin(ServerLevel level, int x, int z);

        void end(ServerLevel level, int x, int z, GenTrace trace);
    }

    /** Decorating holds the read lock; {@link #paused} takes the write lock. */
    private record Entry(Listener listener, GenHeights heights, ReentrantReadWriteLock lock) {}

    private static final ThreadLocal<Entry> DECORATING = new ThreadLocal<>();

    private static final Map<MinecraftServer, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static volatile boolean active;

    /** The only world that is generated here is the one that repeats the host's. */
    public static volatile boolean repeating;
    private static final java.util.Set<String> FAILURES = ConcurrentHashMap.newKeySet();

    private GenHooks() {}

    /**
     * True when a mod may fail like this: some prepare their structures when a server starts, and the world that repeats
     * the host's has never been started. What is missing then is different from the host's, who sends its blocks.
     */
    public static boolean forgives(RuntimeException e) {
        if (!repeating) return false;
        if (FAILURES.add(String.valueOf(e.getMessage()))) {
            PermaLan.INSTANCE.getLOG().warn("Replica: a mod could not generate something here, the host sends it: {}", e.toString());
        }
        return true;
    }

    public static void install(MinecraftServer server, Listener listener) {
        ENTRIES.put(server, new Entry(listener, new GenHeights(), new ReentrantReadWriteLock()));
        active = true;
    }

    public static void remove(MinecraftServer server) {
        ENTRIES.remove(server);
        active = !ENTRIES.isEmpty();
    }

    /**
     * Runs the action while no chunk is being decorated, so that what it saves and the log agree on which chunks are
     * done. If a decoration takes too long it runs anyway; the comparison of the chunks finds what that breaks.
     */
    public static void paused(MinecraftServer server, Runnable action) {
        Entry e = ENTRIES.get(server);
        boolean locked = false;
        try {
            locked = e != null && e.lock.writeLock().tryLock(2, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        try {
            action.run();
        } finally {
            if (locked) e.lock.writeLock().unlock();
        }
    }

    public static GenHeights heights(MinecraftServer server) {
        Entry e = ENTRIES.get(server);
        return e == null ? null : e.heights;
    }

    public static void decorationStart(WorldGenLevel level, ChunkAccess chunk) {
        if (!active) return;
        try {
            ServerLevel server = level.getLevel();
            Entry e = ENTRIES.get(server.getServer());
            if (e == null) return;
            e.lock.readLock().lock();
            DECORATING.set(e);
            int x = chunk.getPos().getMinBlockX() >> 4, z = chunk.getPos().getMinBlockZ() >> 4;
            e.heights.pin(level, x, z);
            GenTrace.Expected expected = e.listener.begin(server, x, z);
            if (expected != null) GenTrace.begin(level, x, z, expected);
        } catch (Exception ex) {
            PermaLan.INSTANCE.getLOG().warn("Replica: could not trace a chunk", ex);
        }
    }

    public static void decorationEnd(WorldGenLevel level, ChunkAccess chunk) {
        if (!active && DECORATING.get() == null) return;
        Entry e = DECORATING.get();
        if (e == null) return;
        try {
            GenTrace trace = GenTrace.end();
            if (trace != null) e.listener.end(level.getLevel(), chunk.getPos().getMinBlockX() >> 4, chunk.getPos().getMinBlockZ() >> 4, trace);
        } catch (Exception ex) {
            PermaLan.INSTANCE.getLOG().warn("Replica: could not trace a chunk", ex);
        } finally {
            DECORATING.remove();
            e.lock.readLock().unlock();
        }
    }
}
