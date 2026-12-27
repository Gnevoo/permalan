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
        /** Attempts in a row to get back into the world after having lost it. */
        val rejoins: Int = 0,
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
            val before = session
            session = Session(
                cloudId = cloudId,
                accountId = accountId,
                worldName = worldName,
                selfName = selfName,
                role = role,
                hostId = hostId,
                inWorld = inWorld,
                rejoins = if (before != null && before.cloudId == cloudId && role == ROLE_GUEST) before.rejoins else 0,
            )
        }
    }

    @JvmStatic
    fun current(): Session? = session

    /** Who came in without the invite's own way does not know it otherwise. */
    fun hostIs(id: String) {
        synchronized(lock) {
            val cur = session ?: return
            if (cur.role == ROLE_GUEST && cur.hostId != id) session = cur.copy(hostId = id)
        }
    }

    @JvmStatic
    fun markInWorld() {
        synchronized(lock) {
            val cur = session ?: return
            if (!cur.inWorld) {
                session = cur.copy(inWorld = true, rejoins = 0)
            }
        }
    }

    @JvmStatic
    fun markPrompting() {
        synchronized(lock) {
            val cur = session ?: return
            session = cur.copy(inWorld = false, rejoins = cur.rejoins + 1)
        }
    }

    @JvmStatic
    fun clear() {
        synchronized(lock) {
            session = null
        }
    }
}
