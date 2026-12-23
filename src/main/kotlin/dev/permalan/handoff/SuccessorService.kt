package dev.permalan.handoff

import dev.hopline.compat.isOwner
import dev.permalan.PermaLan
import dev.permalan.client.HostController
import dev.permalan.client.PermaLanClient
import dev.permalan.link.Link
import dev.permalan.replica.ForeignChunks
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import net.minecraft.server.MinecraftServer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Host-side successor selection and status broadcasting over `permalan:link`. */
object SuccessorService {
    private val reports = ConcurrentHashMap<UUID, PeerReport>()
    private val mods = ConcurrentHashMap<UUID, HostMods>()
    private val firstSeenMs = ConcurrentHashMap<UUID, Long>()
    private val announcedTo = ConcurrentHashMap.newKeySet<UUID>()

    private var picker: SuccessorPicker? = null
    private var pickerModsHash: String? = null
    private var lastStatus: SuccessorStatus? = null

    @Volatile
    var current: Choice? = null
        private set

    @Volatile
    var recommended: String? = null
        private set

    fun register() {
        LinkRouter.onGuest(LinkMessages.REPORT) { player, body ->
            val report = PeerReport.decode(body) ?: return@onGuest
            reports[player.uuid] = report
            firstSeenMs.putIfAbsent(player.uuid, System.currentTimeMillis())
        }
        LinkRouter.onGuest(LinkMessages.MODS) { player, body ->
            HostMods.compare(body)?.let { mods[player.uuid] = it }
        }
    }

    /** Call on the server thread about once per second while hosting. */
    fun serverTick(server: MinecraftServer) {
        if (server !is IntegratedServer || !PermaLanClient.isPermanentWorld(server) || !HostController.isSessionActive()) {
            return
        }
        val players = server.playerList.players
        val onlineIds = HashSet<UUID>(players.size)
        val guests = ArrayList<net.minecraft.server.level.ServerPlayer>(players.size)
        var hostName: String? = null
        for (player in players) {
            onlineIds.add(player.uuid)
            if (isOwner(server, player)) {
                hostName = player.gameProfile.name
            } else {
                guests.add(player)
            }
        }
        reports.keys.retainAll(onlineIds)
        mods.keys.retainAll(onlineIds)
        firstSeenMs.keys.retainAll(onlineIds)
        announcedTo.retainAll(onlineIds)

        val now = System.currentTimeMillis()
        val candidates = guests.filterNot { HandoffHost.isResting(it.uuid) }.map { player ->
            val seenAt = firstSeenMs.getOrPut(player.uuid) { now }
            //? if >=1.20.2 {
            val pingMs = player.connection.latency()
            //?} else {
            /*val pingMs = player.latency
            *///?}
            Candidate(
                name = player.gameProfile.name,
                pingMs = pingMs,
                connectedMs = (now - seenAt).coerceAtLeast(0L),
                report = reports[player.uuid],
                mods = modsOf(player.uuid),
            )
        }

        val modsHash = currentModsHash()
        val activePicker = picker?.takeIf { pickerModsHash == modsHash }
            ?: SuccessorPicker(modsHash).also {
                picker = it
                pickerModsHash = modsHash
            }

        // With such a mod nothing can be passed on from here, whoever is there.
        val choice = if (ForeignChunks.present) null else activePicker.update(now, candidates, HostController.priorityHosts)
        current = choice
        if (ForeignChunks.present) {
            if (guests.isNotEmpty()) players.firstOrNull { isOwner(server, it) }?.let { HandoffNews.foreignChunks(it.uuid) }
        } else if (choice == null) {
            for (guest in guests) {
                val c = candidates.firstOrNull { it.name == guest.gameProfile.name } ?: continue
                SuccessorPicker.obstacle(c, modsHash)?.let { HandoffNews.obstacle(guest.uuid, c, it) }
            }
        }
        recommended = candidates
            .filter { !ForeignChunks.present && SuccessorPicker.eligible(it, modsHash) }
            .maxWithOrNull(
                compareBy<Candidate>({ SuccessorPicker.score(it) }, { it.connectedMs })
                    .thenByDescending { it.name.trim().lowercase() },
            )
            ?.name

        val effectiveHost = hostName ?: Minecraft.getInstance().user.name
        val status = SuccessorStatus(host = effectiveHost, next = choice?.name)
        val statusChanged = status != lastStatus
        if (statusChanged) {
            lastStatus = status
            announcedTo.clear()
        }
        val framed = LinkMessages.frame(LinkMessages.STATUS, status.encode())
        for (guest in guests) {
            if (statusChanged || guest.uuid !in announcedTo) {
                if (Link.toGuest(guest, framed)) {
                    announcedTo.add(guest.uuid)
                }
            }
        }
    }

    fun modsOf(id: UUID): HostMods? = mods[id]?.without(HostController.ignoredMods)

    fun reset() {
        HandoffNews.reset()
        mods.clear()
        reports.clear()
        firstSeenMs.clear()
        announcedTo.clear()
        picker = null
        pickerModsHash = null
        lastStatus = null
        current = null
        recommended = null
    }

    private fun currentModsHash(): String {
        pickerModsHash?.let { return it }
        return PermaLan.modsHash().also { pickerModsHash = it }
    }
}
