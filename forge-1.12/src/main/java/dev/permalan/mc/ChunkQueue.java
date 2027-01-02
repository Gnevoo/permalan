// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc;

/** What PermaLAN's mixin adds to the chunk storage of a dimension. */
public interface ChunkQueue {
    /** Chunks in memory that are not in their file yet. */
    int permalan$waiting();
}
