// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc;

import dev.hopline.mc.LevelResource;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;

import java.nio.file.Path;

/** Where a world is on the disk, known from the moment its server object exists. */
public final class LevelStorage {
    private final MinecraftServer server;

    public LevelStorage(MinecraftServer server) {
        this.server = server;
    }

    public String getLevelId() {
        return server.getFolderName();
    }

    public Path getLevelPath(LevelResource ignored) {
        return Minecraft.getMinecraft().getSaveLoader().getFile(server.getFolderName(), ".").toPath().normalize();
    }
}
