// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc;

/** What PermaLAN's mixin adds to the client. */
public interface TaskQueueOwner {
    /** True while this thread holds the lock of the game's scheduled tasks. */
    boolean permalan$holdsTaskQueue();
}
