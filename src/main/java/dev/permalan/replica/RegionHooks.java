// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.chunk.storage.IOWorker;

/**
 * Everything Minecraft saves per column (chunks, entities, points of interest, and what mods keep the same way) goes
 * through IOWorker. The host copies it from here; in the shadow world the host's version is merged in here.
 */
public final class RegionHooks {
    public interface Sink {
        /** False: this world's own version of the folder is never written (entities of a world that does not tick). */
        boolean accepts(String folder);

        /** Asked when a column is taken from the world: since 1.21.2 that may be long before it is stored. Any thread. */
        default long moment() {
            return 0;
        }

        /** What to store of a column as it was at [moment]; null when it is now empty. May run on any thread. */
        CompoundTag store(String folder, int x, int z, CompoundTag tag, long moment);

        /** What Minecraft gets to see of a stored column; null for nothing. */
        CompoundTag load(String folder, int x, int z, CompoundTag tag);
    }

    private static final Map<Path, Sink> SINKS = new ConcurrentHashMap<>();
    private static final List<WeakReference<IOWorker>> WORKERS = new ArrayList<>();
    private static final ThreadLocal<Boolean> DIRECT = new ThreadLocal<>();
    private static final ThreadLocal<Recorder> RECORDING = new ThreadLocal<>();
    private static volatile boolean active;

    private RegionHooks() {}

    /** Install before the levels of that world are created. */
    public static void install(Path world, Sink sink) {
        SINKS.put(normal(world), sink);
        active = true;
    }

    public static void remove(Path world) {
        SINKS.remove(normal(world));
        active = !SINKS.isEmpty();
    }

    public static Path normal(Path p) {
        return p.toAbsolutePath().normalize();
    }

    /** Runs an operation of this thread on a worker without the sink seeing it. */
    public static <T> T direct(java.util.function.Supplier<T> action) {
        DIRECT.set(true);
        try {
            return action.get();
        } finally {
            DIRECT.remove();
        }
    }

    public interface Recorder {
        void column(String folder, int x, int z, CompoundTag tag);
    }

    /** What [action] stores on this thread goes to [to] and not to the disk. */
    public static void record(Recorder to, Runnable action) {
        RECORDING.set(to);
        try {
            action.run();
        } finally {
            RECORDING.remove();
        }
    }

    /** True when the column was only to be recorded. */
    public static boolean recorded(Path folder, int x, int z, java.util.function.Supplier<CompoundTag> tag) {
        Recorder to = active ? RECORDING.get() : null;
        if (to == null || folder == null) return false;
        to.column(name(folder), x, z, tag.get());
        return true;
    }

    /** Takes a column out of the file. */
    public static java.util.concurrent.CompletableFuture<Void> delete(IOWorker worker, net.minecraft.world.level.ChunkPos pos) {
        //? if >=1.21.2 {
        /*return worker.store(pos, () -> null);
        *///?} else
        return worker.store(pos, null);
    }

    /** Told of finished chunks when they are taken from the world, which some mods and versions store much later. */
    public interface Saves {
        /** [byAMod]: stored by another mod, on threads of its own. */
        void begin(net.minecraft.world.level.chunk.LevelChunk chunk, boolean byAMod);

        /** There was nothing to store after all. */
        void nothing(net.minecraft.world.level.chunk.LevelChunk chunk);
    }

    public static volatile Saves saves;

    // ---- called by the mixins

    public static void saving(net.minecraft.world.level.chunk.ChunkAccess chunk, boolean byAMod) {
        var to = saves;
        if (to != null && finished(chunk) instanceof net.minecraft.world.level.chunk.LevelChunk c) to.begin(c, byAMod);
    }

    public static void notSaved(net.minecraft.world.level.chunk.ChunkAccess chunk) {
        var to = saves;
        if (to != null && finished(chunk) instanceof net.minecraft.world.level.chunk.LevelChunk c) to.nothing(c);
    }

    private static net.minecraft.world.level.chunk.ChunkAccess finished(net.minecraft.world.level.chunk.ChunkAccess chunk) {
        return chunk instanceof net.minecraft.world.level.chunk.ImposterProtoChunk wrapper ? wrapper.getWrapped() : chunk;
    }

    public static void created(IOWorker worker) {
        synchronized (WORKERS) {
            WORKERS.removeIf(w -> w.get() == null);
            WORKERS.add(new WeakReference<>(worker));
        }
    }

    public static boolean active() {
        return active && DIRECT.get() == null && RECORDING.get() == null;
    }

    /**
     * The live workers of a world by folder, relative to the world and with '/'. One that is closed never answers any
     * more: Supplementaries opens and closes a dimension of its own when the server starts.
     */
    public static Map<String, IOWorker> workers(Path world) {
        Path root = normal(world);
        Map<String, IOWorker> out = new java.util.HashMap<>();
        synchronized (WORKERS) {
            for (WeakReference<IOWorker> ref : WORKERS) {
                IOWorker w = ref.get();
                Path folder = w == null || ((Folder) w).permalan$isClosed() ? null : ((Folder) w).permalan$folder();
                if (folder != null && folder.startsWith(root)) out.put(name(root, folder), w);
            }
        }
        return out;
    }

    public static Sink sink(Path folder) {
        for (var e : SINKS.entrySet()) if (folder.startsWith(e.getKey())) return e.getValue();
        return null;
    }

    public static String name(Path folder) {
        for (Path root : SINKS.keySet()) if (folder.startsWith(root)) return name(root, folder);
        return folder.toString();
    }

    private static String name(Path root, Path folder) {
        return root.relativize(folder).toString().replace('\\', '/');
    }

    /** Implemented by IOWorker through the mixin. */
    public interface Folder {
        Path permalan$folder();

        boolean permalan$isClosed();

        /** For workers that end in a way of their own. */
        void permalan$closed();
    }
}
