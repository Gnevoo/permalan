package dev.permalan.replica;

import java.util.List;
import java.util.Map;
import net.minecraft.world.level.ChunkPos;

/** What {@link RingsAhead} needs of the places of a dimension's structures. */
public interface Rings {
    void permalan$known(Map<String, List<ChunkPos>> rings);

    Map<String, List<ChunkPos>> permalan$found();
}
