// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.setup

import dev.hopline.compat.openLink
import dev.permalan.PermaLan
import net.minecraft.client.Minecraft

/** Holds the current sign-in link so players can copy it if the browser fails to open. */
class SignInLink {
    @Volatile
    var url: String? = null
        private set

    fun open(url: String) {
        this.url = url
        Minecraft.getInstance().execute {
            try {
                openLink(url)
            } catch (e: Exception) {
                PermaLan.LOG.warn("Could not open sign-in link in browser: {}", e.javaClass.simpleName)
            }
        }
    }

    fun copy() {
        val current = url ?: return
        Minecraft.getInstance().keyboardHandler.clipboard = current
    }

    fun clear() {
        url = null
    }
}
