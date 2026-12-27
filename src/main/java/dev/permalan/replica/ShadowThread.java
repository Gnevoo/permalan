// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * The thread a shadow world lives on. Other mods are told nothing about the chunks of that world: they expect one
 * server per game, one that has been started, and would fail or mix it up with the world that is being played.
 * Refers to nothing of Minecraft, as it is asked long before the game is loaded.
 */
public final class ShadowThread extends Thread {
    private static final AtomicInteger RUNNING = new AtomicInteger();

    public ShadowThread(Runnable work, String name) {
        super(work, name);
    }

    @Override
    public void run() {
        RUNNING.incrementAndGet();
        try {
            super.run();
        } finally {
            RUNNING.decrementAndGet();
        }
    }

    /** True on the thread of a shadow world. */
    public static boolean here() {
        return RUNNING.get() > 0 && Thread.currentThread() instanceof ShadowThread;
    }
}
