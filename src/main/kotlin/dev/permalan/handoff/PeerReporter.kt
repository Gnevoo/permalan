// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.permalan.PermaLan
import dev.permalan.client.ActiveJoin
import dev.permalan.link.Link
import net.minecraft.client.Minecraft
import java.util.concurrent.atomic.AtomicBoolean

/** Guest-side reporter sending machine stats to the host and storing the host's successor status. */
object PeerReporter {
    private const val SEND_INTERVAL_MS = 10_000L
    private const val RETRY_INTERVAL_MS = 1_000L
    private const val BYTES_PER_MB = 1024L * 1024L

    @Volatile
    var status: SuccessorStatus? = null
        private set

    /** What the host says about the next one. Null in other worlds, and with a host that does not say. */
    @Volatile
    var overview: HandoffOverview? = null
        private set

    @Volatile
    private var cachedModsHash: String? = null
    private val hashing = AtomicBoolean(false)

    private var nextSendAtMs = 0L
    private var wasGuestInWorld = false
    private var modsSent = false
    private val memory = newMeasure()

    fun register() {
        LinkRouter.onHost(LinkMessages.STATUS) { body ->
            status = SuccessorStatus.decode(body)
        }
        LinkRouter.onHost(LinkMessages.OVERVIEW) { body ->
            overview = HandoffOverview.decode(body)
        }
    }

    fun tick(mc: Minecraft) {
        val active = ActiveJoin.current()
        val inGuestWorld = active != null &&
            active.role == ActiveJoin.ROLE_GUEST &&
            active.inWorld &&
            mc.level != null &&
            !mc.isLocalServer
        if (!inGuestWorld) {
            // The host may say who is next before this game counts as being in its world, and says it only once.
            if (wasGuestInWorld || (mc.level == null || mc.isLocalServer) && (status != null || overview != null)) {
                clear()
            }
            return
        }
        if (!wasGuestInWorld) {
            wasGuestInWorld = true
            modsSent = false
            nextSendAtMs = 0L
        }

        val now = System.currentTimeMillis()
        memory.sample(now)
        if (now < nextSendAtMs) return

        val modsHash = ensureModsHash()
        if (modsHash == null) {
            nextSendAtMs = now + RETRY_INTERVAL_MS
            return
        }

        if (!modsSent) modsSent = Link.toHost(LinkMessages.frame(LinkMessages.MODS, HostMods.encode()))
        val rt = Runtime.getRuntime()
        val maxBytes = rt.maxMemory()
        val report = PeerReport(
            protocol = PeerReport.PROTOCOL,
            modsHash = modsHash,
            cloudAccess = true,
            maxHeapMb = (maxBytes / BYTES_PER_MB).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
            freeHeapMb = (freeBytes / BYTES_PER_MB).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
            cores = rt.availableProcessors().coerceAtLeast(0),
            // No guest-side direct/relay status is exposed in PermaLanStatus/JoinFlow.
            direct = true,
            noCopies = !Reach.copies,
        )
        val sent = Link.toHost(LinkMessages.frame(LinkMessages.REPORT, report.encode()))
        nextSendAtMs = now + if (sent) SEND_INTERVAL_MS else RETRY_INTERVAL_MS
    }

    /** Of the memory in use, by somebody who does not want to know what it was before. */
    fun newMeasure() = MemoryUse { Runtime.getRuntime().run { totalMemory() - freeMemory() } }

    /** Memory in use, as of the last seconds. */
    val usedBytes: Long get() = memory.used

    /** Memory that this game could still use, as of the last seconds. */
    val freeBytes: Long get() = (Runtime.getRuntime().maxMemory() - memory.used).coerceAtLeast(0L)

    /**
     * Whether [bytes] more fit in this game, which uses [used], and also in the computer: what the game may use and has
     * not asked for yet may be long gone to other programs, and then everything there comes to a halt.
     */
    fun hasRoom(bytes: Long, used: Long): Boolean =
        Runtime.getRuntime().let { fitsInMemory(bytes, used, it.totalMemory(), it.maxMemory()) { ComputerMemory.free } }

    fun clear() {
        status = null
        overview = null
        wasGuestInWorld = false
        nextSendAtMs = 0L
    }

    private fun ensureModsHash(): String? {
        cachedModsHash?.let { return it }
        if (hashing.compareAndSet(false, true)) {
            Thread({
                try {
                    cachedModsHash = PermaLan.modsHash()
                } finally {
                    hashing.set(false)
                }
            }, "PermaLAN-ModsHash").apply { isDaemon = true }.start()
        }
        return cachedModsHash
    }
}
