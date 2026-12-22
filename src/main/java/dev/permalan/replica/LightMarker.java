package dev.permalan.replica;

import java.util.concurrent.CompletableFuture;
import net.minecraft.world.level.ChunkPos;

/**
 * Before 1.20.2 the light engine cannot be asked when it is done. This position goes through its queue like any other
 * and says when its turn has come.
 */
//? if <1.20.2 {
/*public final class LightMarker extends ChunkPos {
    public final CompletableFuture<Void> reached = new CompletableFuture<>();

    public LightMarker() {
        super(0, 0);
    }
}
*///?} else
final class LightMarker {}
