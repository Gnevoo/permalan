package dev.permalan.handoff

import dev.permalan.PermaLan
import dev.permalan.host.ModChange
import dev.permalan.host.ModList
import dev.permalan.mods.ModCheck
import dev.permalan.replica.ReplicaLog

/**
 * What tells a guest's mods from the host's, for the world to go on there. Versions may differ, like when the world is
 * opened from the cloud. A mod that is missing would lose its blocks, and one more would be needed by everybody else.
 */
data class HostMods(val missing: List<String>, val extra: List<String>, val changed: List<ModChange>) {
    val fits: Boolean get() = missing.isEmpty() && extra.isEmpty()

    companion object {
        /** Parts of other mods and client-only ones: they come and go with versions and never touch the world. */
        private const val MINOR = '~'

        /** This computer's mods, as sent to the host. */
        fun encode(): ByteArray = encode(PermaLan.modListProvider(), PermaLan.nestedModIds() + PermaLan.clientOnlyModIds())

        internal fun encode(mods: List<String>, minor: Set<String>): ByteArray = ReplicaLog.deflate(
            ModCheck.normalize(mods).sorted()
                .joinToString("\n") { if (it.substringBefore('@') in minor) "$MINOR$it" else it }.toByteArray(),
        )

        /** Null when it cannot be read. */
        fun compare(theirs: ByteArray): HostMods? =
            compare(PermaLan.modListProvider(), PermaLan.nestedModIds() + PermaLan.clientOnlyModIds(), theirs)

        internal fun compare(mods: List<String>, minor: Set<String>, theirs: ByteArray): HostMods? {
            val lines = try {
                ReplicaLog.inflate(theirs).toString(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }
            } catch (_: Exception) {
                return null
            }
            val theirMinor = lines.filter { it[0] == MINOR }.mapTo(HashSet()) { it.drop(1).substringBefore('@') }
            val ours = ModCheck.normalize(mods)
            val diff = ModList.diff(ours, lines.map { it.removePrefix(MINOR.toString()) })
            val ignored = minor + theirMinor
            return HostMods(
                diff.missing.filter { it !in ignored },
                diff.extra.filter { it !in ignored },
                diff.changed.filter { it.id !in ignored },
            )
        }
    }
}
