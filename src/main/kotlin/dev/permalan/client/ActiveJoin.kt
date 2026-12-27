// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

object ActiveJoin {
    const val ROLE_GUEST = "guest"
    const val ROLE_HOST = "host"

    data class Session(
        val cloudId: String,
        val accountId: String,
        val worldName: String,
        val selfName: String,
        val role: String,
        val hostId: String? = null,
        val inWorld: Boolean = false,
    )

    private val lock = Any()

    @Volatile
    private var session: Session? = null

    @JvmStatic
    fun set(
        cloudId: String,
        accountId: String,
        worldName: String,
        selfName: String,
        role: String,
        hostId: String? = null,
        inWorld: Boolean = false,
    ) {
        synchronized(lock) {
            session = Session(
                cloudId = cloudId,
                accountId = accountId,
                worldName = worldName,
                selfName = selfName,
                role = role,
                hostId = hostId,
                inWorld = inWorld,
            )
        }
    }

    @JvmStatic
    fun current(): Session? = session

    @JvmStatic
    fun markInWorld() {
        synchronized(lock) {
            val cur = session ?: return
            if (!cur.inWorld) {
                session = cur.copy(inWorld = true)
            }
        }
    }

    @JvmStatic
    fun markPrompting() {
        synchronized(lock) {
            val cur = session ?: return
            if (cur.inWorld) {
                session = cur.copy(inWorld = false)
            }
        }
    }

    @JvmStatic
    fun clear() {
        synchronized(lock) {
            session = null
        }
    }
}
