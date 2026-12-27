// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import java.util.Locale
import java.util.UUID

/** What the creator of a permanent world can let another player do. */
enum class Permission(val id: String) {
    /** PermaLAN's menu, its commands and the world's settings, hosting or not. */
    MENU("menu"),

    /** The game's commands, as an operator. */
    COMMANDS("commands"),

    /** `/skin` for their own skin. */
    SKIN("skin"),

    /** Which mods the world has and which ones are not compared. Needs the player's key: see [WorldAuthority.verify]. */
    MODS("mods"),
    ;

    companion object {
        fun byId(id: String): Permission? = values().firstOrNull { it.id == id.trim().lowercase(Locale.ROOT) }
    }
}

/** Whoever made the world permanent. [key] is what proves it; the name and UUID are for the game and the screens. */
data class Creator(val uuid: UUID, val name: String, val key: String)

/** A player with permissions. With a [key], only the PC that has it counts as that player (see [WorldPermissions.memberFor]). */
data class Member(val uuid: UUID, val name: String, val permissions: Set<Permission>, val key: String? = null)

/**
 * Who may do what in a permanent world. The creator can do everything, whoever hosts; hosting gives nothing by itself.
 * Every change is a new [revision], so an old copy put back in the cloud is recognised.
 */
data class WorldPermissions(
    val cloudId: String,
    val revision: Long,
    val creator: Creator,
    val members: List<Member> = emptyList(),
) {
    fun isCreator(key: String?): Boolean = key != null && key == creator.key

    /**
     * The member [uuid] is. Without a premium account a UUID only says which name somebody typed, so a member whose
     * key is known has to have proved it ([provenKey]), unless Mojang [authenticated] the player.
     */
    fun memberFor(uuid: UUID?, provenKey: String?, authenticated: Boolean = false): Member? =
        members.firstOrNull { it.uuid == uuid && (it.key == null || authenticated || it.key == provenKey) }

    /** The same for the creator, whose key is always known. */
    fun isCreator(uuid: UUID?, provenKey: String?, authenticated: Boolean): Boolean =
        isCreator(provenKey) || (authenticated && uuid == creator.uuid)

    fun may(permission: Permission, uuid: UUID?, provenKey: String?, authenticated: Boolean = false): Boolean =
        isCreator(uuid, provenKey, authenticated) ||
            memberFor(uuid, provenKey, authenticated)?.permissions?.contains(permission) == true

    /** Whether a signature made with [key] counts for [permission], whoever plays with it. */
    fun keyMay(permission: Permission, key: String): Boolean =
        isCreator(key) || members.any { it.key == key && permission in it.permissions }

    /** Gives [member] exactly its permissions; without any it stops being a member. */
    fun with(member: Member): WorldPermissions {
        if (member.uuid == creator.uuid) return this
        val others = members.filterNot { it.uuid == member.uuid }
        val next = if (member.permissions.isEmpty()) others else others + member
        return copy(members = next.sortedBy { it.name.lowercase(Locale.ROOT) })
    }

    fun member(uuid: UUID): Member? = members.firstOrNull { it.uuid == uuid }

    companion object {
        const val MAX_MEMBERS = 100
    }
}
