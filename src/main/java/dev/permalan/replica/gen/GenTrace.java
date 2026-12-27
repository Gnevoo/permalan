// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica.gen;

import dev.permalan.replica.ChunkNbt;
import dev.permalan.replica.GenRecord;
import dev.permalan.replica.StateHash;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * One chunk's decoration, split into segments (one per placed feature or structure). The host records it; the
 * successor runs the same decoration and compares. What a mod does differently on each computer is undone and
 * replaced by the host's blocks before any neighbour is decorated, so a difference never spreads.
 */
public final class GenTrace {
    /** Positions: chunk of the nine (3 bits z, x) and section in the high bits, then y, z, x. Last state of each block. */
    public record Segment(String name, long hash, int[] positions, BlockState[] states) {}

    /** What the host recorded for the chunk being repeated. */
    public interface Expected {
        /** Only record. */
        Expected NONE = new Expected() {
            @Override
            public String lights() {
                return "";
            }

            @Override
            public long hash() {
                return 0;
            }

            @Override
            public Segment literal(String kind) {
                return null;
            }

            @Override
            public List<Segment> full() {
                return null;
            }

            @Override
            public void different(String kind) {}
        };

        /** One hex digit per light value read. */
        String lights();

        /** Sum of the shares of all segments that are not literal. */
        long hash();

        /** The host's blocks for the next segment of this kind, when it always sends them; otherwise null. */
        Segment literal(String kind);

        /** All the host's segments that changed something. May wait for the network. Null when they cannot be had. */
        List<Segment> full();

        /** The first kind that came out different. */
        void different(String kind);
    }

    /** A finished segment of the successor: its writes are [from, to) of the log. */
    private record Mark(String name, long hash, int from, int to) {}

    private static final ThreadLocal<GenTrace> CURRENT = new ThreadLocal<>();
    private static final AtomicInteger ACTIVE = new AtomicInteger();

    private final WorldGenLevel level;
    private final Expected expected;
    private final boolean recording;
    private final int cx, cz, minSection;
    private final IdentityHashMap<LevelChunkSection, Integer> index = new IdentityHashMap<>();
    private final StringBuilder lights = new StringBuilder();
    private final List<Segment> segments = new ArrayList<>();
    private final List<Mark> marks = new ArrayList<>();
    private int[] positions = new int[256];
    private BlockState[] states = new BlockState[256], olds = new BlockState[256];
    private int n, start, lightIndex;
    private long hash, total;
    private boolean paused;

    private GenTrace(WorldGenLevel level, int cx, int cz, Expected expected) {
        this.level = level;
        this.cx = cx;
        this.cz = cz;
        this.expected = expected;
        this.recording = expected == Expected.NONE;
        //? if >=1.21.2 {
        /*minSection = level.getMinSectionY();
        *///?} else {
        minSection = level.getMinSection();
        //?}
        for (int i = 0; i < 9; i++) {
            LevelChunkSection[] s = level.getChunk(cx + i % 3 - 1, cz + i / 3 - 1).getSections();
            for (int y = 0; y < s.length; y++) index.put(s[y], i << 8 | y);
        }
    }

    static void begin(WorldGenLevel level, int cx, int cz, Expected expected) {
        CURRENT.set(new GenTrace(level, cx, cz, expected));
        ACTIVE.incrementAndGet();
    }

    static GenTrace end() {
        GenTrace t = CURRENT.get();
        if (t == null) return null;
        try {
            t.close("tail");
            if (!t.recording) t.finish();
        } finally {
            CURRENT.remove();
            ACTIVE.decrementAndGet();
        }
        return t;
    }

    public String lights() {
        return lights.toString();
    }

    /** One entry per segment that ran, also those without writes. Only when recording. */
    public List<Segment> segments() {
        return segments;
    }

    public static boolean on() {
        return ACTIVE.get() > 0 && CURRENT.get() != null;
    }

    public static WorldGenLevel level() {
        return CURRENT.get().level;
    }

    /** Another thread may still be computing the light, so what is read is part of the result: the successor sees the host's. */
    public static int light(int actual) {
        GenTrace t = CURRENT.get();
        String host = t.expected.lights();
        int v = t.lightIndex < host.length() ? Character.digit(host.charAt(t.lightIndex++), 16) : actual;
        t.lights.append(Character.forDigit(v & 15, 16));
        return v;
    }

    /** After every section write anywhere in the game: must cost nothing when no chunk is being traced. */
    public static void write(LevelChunkSection section, int x, int y, int z, BlockState state, BlockState old) {
        if (ACTIVE.get() == 0) return;
        GenTrace t = CURRENT.get();
        if (t == null || t.paused) return;
        Integer s = t.index.get(section);
        if (s != null) t.add(s << 12 | y << 8 | z << 4 | x, state, old);
    }

    private void add(int position, BlockState state, BlockState old) {
        if (n == positions.length) {
            positions = Arrays.copyOf(positions, n * 2);
            states = Arrays.copyOf(states, n * 2);
            olds = Arrays.copyOf(olds, n * 2);
        }
        positions[n] = position;
        states[n] = state;
        olds[n++] = old;
        hash += ChunkNbt.mix(position, StateHash.of(state)); // a sum: mods may write in another order
    }

    /** Closes the segment that has just run. */
    public static void mark(String name) {
        GenTrace t = CURRENT.get();
        if (t != null) t.close(name);
    }

    private void close(String name) {
        if (recording) {
            segments.add(segment(name));
            n = 0;
        } else {
            Segment literal = expected.literal(name);
            if (literal != null) {
                if (literal.hash() != hash) {
                    undo(start);
                    apply(literal);
                }
                // From here on it is the host's: if something later has to be undone, this stays logged as such.
                marks.add(new Mark(name, 0, start, n));
            } else {
                total += GenRecord.share(name, hash);
                marks.add(new Mark(name, hash, start, n));
            }
        }
        start = n;
        hash = 0;
    }

    private Segment segment(String name) {
        Int2ObjectLinkedOpenHashMap<BlockState> last = new Int2ObjectLinkedOpenHashMap<>();
        for (int i = 0; i < n; i++) last.put(positions[i], states[i]);
        return new Segment(name, hash, last.keySet().toIntArray(), last.values().toArray(new BlockState[0]));
    }

    private void undo(int to) {
        paused = true;
        for (int i = n - 1; i >= to; i--) set(positions[i], olds[i]);
        paused = false;
        n = to;
    }

    /** Applied as ordinary writes, so that they can be undone too. */
    private void apply(Segment s) {
        for (int i = 0; i < s.positions().length; i++) set(s.positions()[i], s.states()[i]);
    }

    private void set(int position, BlockState state) {
        int s = position >> 12, i = s >> 8, y = s & 255;
        level.setBlock(new BlockPos((cx + i % 3 - 1) * 16 + (position & 15), (y + minSection) * 16 + (position >> 8 & 15),
                (cz + i / 3 - 1) * 16 + (position >> 4 & 15)), state, 2 | 16);
    }

    /** When the sums differ: from the first different segment on, everything is the host's. */
    private void finish() {
        if (total == expected.hash()) return;
        List<Segment> host = expected.full();
        if (host == null) return; // the check of the finished chunk will find it
        int h = 0;
        for (Mark m : marks) {
            if (m.from == m.to) continue;
            Segment s = h < host.size() ? host.get(h) : null;
            // A literal segment is already the host's.
            if (s != null && s.name().equals(m.name) && (m.hash == 0 || m.hash == s.hash())) {
                h++;
                continue;
            }
            undo(m.from);
            break;
        }
        if (h < host.size()) expected.different(host.get(h).name());
        for (; h < host.size(); h++) apply(host.get(h));
    }
}
