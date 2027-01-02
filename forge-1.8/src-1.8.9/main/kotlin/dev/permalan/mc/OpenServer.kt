// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc

import net.minecraft.client.Minecraft
import net.minecraft.server.integrated.IntegratedServer

/** The server of the world that is open. The game starts with one that has no world, which stays until the first one. */
val Minecraft.openServer: IntegratedServer? get() = integratedServer?.takeIf { it.folderName != null }
