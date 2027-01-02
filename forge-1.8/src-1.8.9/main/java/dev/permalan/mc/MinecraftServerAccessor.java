// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc;

/** What PermaLAN's mixin adds to the server. */
public interface MinecraftServerAccessor {
    LevelStorage getStorageSource();

    int permalan$tickCount();

    Thread permalan$thread();

    /** Saves every dimension; the game keeps its own method to itself. */
    void permalan$saveWorlds();
}
