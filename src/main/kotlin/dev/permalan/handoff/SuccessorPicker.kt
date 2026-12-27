// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

data class Candidate(
    val name: String,
    val pingMs: Int,
    val connectedMs: Long,
    val report: PeerReport?,
    val mods: HostMods? = null,
)

data class Choice(val name: String, val reason: Reason, val score: Int)

enum class Reason { PRIORITY, BEST }

/** Why a guest cannot be the next host. */
enum class Obstacle { NO_REPORT, PROTOCOL, CLOUD, CHUNKS, MODS, MEMORY }

/** Chooses which connected player becomes the next host. Pure logic, single-threaded. */
class SuccessorPicker(
    private val hostModsHash: String,
    private val switchAfterMs: Long = 60_000,
    private val margin: Int = 10,
) {
    private var previousName: String? = null
    private var previousWasPriority: Boolean = false
    private var challengerName: String? = null
    private var challengerSinceMs: Long = 0L

    /** Call regularly from one thread; returns the current successor or null. */
    fun update(nowMs: Long, candidates: List<Candidate>, priority: List<String>): Choice? {
        // The current successor may dip lower: memory use goes up and down with every garbage collection.
        val current = norm(previousName ?: "")
        val eligible = candidates.filter {
            eligible(it, hostModsHash, if (norm(it.name) == current) KEEP_FREE_HEAP_MB else MIN_FREE_HEAP_MB)
        }
        if (eligible.isEmpty()) {
            forgetState()
            return null
        }
        val byName = eligible.associateBy { norm(it.name) }

        val priorityNames = priority.map { norm(it) }.filter { it.isNotEmpty() }
        val priorityPick = priorityNames.firstNotNullOfOrNull { byName[it] }
        if (priorityPick != null) {
            previousName = priorityPick.name
            previousWasPriority = true
            challengerName = null
            return Choice(priorityPick.name, Reason.PRIORITY, score(priorityPick))
        }

        val best = eligible.maxWithOrNull(
            compareBy<Candidate>({ score(it) }, { it.connectedMs })
                .thenByDescending { norm(it.name) },
        ) ?: return null

        previousWasPriority = false
        val previous = previousName?.let { name -> eligible.firstOrNull { norm(it.name) == norm(name) } }
        if (previous == null || norm(previous.name) == norm(best.name)) {
            challengerName = null
            previousName = best.name
            return Choice(best.name, Reason.BEST, score(best))
        }

        if (score(best) >= score(previous) + margin) {
            if (norm(challengerName ?: "") != norm(best.name)) {
                challengerName = best.name
                challengerSinceMs = nowMs
            }
            if (nowMs - challengerSinceMs >= switchAfterMs) {
                challengerName = null
                previousName = best.name
                return Choice(best.name, Reason.BEST, score(best))
            }
        } else {
            challengerName = null
        }
        return Choice(previous.name, Reason.BEST, score(previous))
    }

    private fun forgetState() {
        previousName = null
        previousWasPriority = false
        challengerName = null
        challengerSinceMs = 0L
    }

    companion object {
        const val MIN_FREE_HEAP_MB = 1024
        const val KEEP_FREE_HEAP_MB = 512

        fun eligible(c: Candidate, hostModsHash: String, minFreeHeapMb: Int = MIN_FREE_HEAP_MB): Boolean =
            obstacle(c, hostModsHash, minFreeHeapMb) == null

        fun obstacle(c: Candidate, hostModsHash: String, minFreeHeapMb: Int = MIN_FREE_HEAP_MB): Obstacle? {
            val report = c.report ?: return Obstacle.NO_REPORT
            val sameMods = report.modsHash.isNotEmpty() && report.modsHash == hostModsHash
            return when {
                report.protocol != PeerReport.PROTOCOL -> Obstacle.PROTOCOL
                !report.cloudAccess -> Obstacle.CLOUD
                report.noCopies -> Obstacle.CHUNKS
                !sameMods && c.mods?.fits != true -> Obstacle.MODS
                report.freeHeapMb < minFreeHeapMb -> Obstacle.MEMORY
                else -> null
            }
        }

        fun score(c: Candidate): Int {
            val report = c.report ?: return 0
            val ping = if (c.pingMs < 0) 250 else c.pingMs
            return Math.round(
                35.0 * clamp01(1.0 - ping / 250.0) +
                    (if (report.direct) 25.0 else 0.0) +
                    20.0 * clamp01(report.freeHeapMb / 4096.0) +
                    10.0 * clamp01(report.cores / 8.0) +
                    10.0 * clamp01(c.connectedMs / 1_800_000.0),
            ).toInt()
        }

        private fun clamp01(v: Double): Double = v.coerceIn(0.0, 1.0)

        private fun norm(name: String): String = name.trim().lowercase()
    }
}
