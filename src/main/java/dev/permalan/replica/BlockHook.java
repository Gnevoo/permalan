// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

/** Block changes of the hosted world. Null (one volatile read) when nobody is being replicated to. */
public final class BlockHook {
    public interface Listener {
        void changed(ServerLevel level, LevelChunk chunk, BlockPos pos, BlockState state);
    }

    public static volatile Listener listener;

    private BlockHook() {}
}
