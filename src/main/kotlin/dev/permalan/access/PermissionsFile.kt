// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import dev.hopline.util.Json
import dev.hopline.util.arr
import dev.hopline.util.obj
import dev.hopline.util.str
import dev.permalan.util.parseJson
import java.util.Base64
import java.util.UUID

/**
 * `worlds/<cloudId>/permissions.json`: the permissions exactly as the creator signed them, with the signature. A file
 * of its own because versions before permissions existed rewrite settings.json without the fields they do not know.
 */
object PermissionsFile {
    private const val PURPOSE = "permalan-permissions-v1"

    fun path(cloudId: String): String = "worlds/$cloudId/permissions.json"

    /** Signs [permissions] with [key], which has to be the creator's. */
    fun encode(permissions: WorldPermissions, key: SigningKey): ByteArray {
        require(permissions.isCreator(key.public)) { "only the creator signs the permissions" }
        val content = toJson(permissions).toString().toByteArray(Charsets.UTF_8)
        val file = JsonObject()
        file.addProperty("version", 1)
        file.addProperty("content", Base64.getEncoder().encodeToString(content))
        file.addProperty("signature", key.sign(permissions.cloudId, PURPOSE, content))
        return Json.compact.toJson(file).toByteArray(Charsets.UTF_8)
    }

    /** The permissions in [bytes], or null unless they are about [cloudId] and signed by the creator they name. */
    fun decode(bytes: ByteArray, cloudId: String): WorldPermissions? = try {
        val file = parseJson(String(bytes, Charsets.UTF_8)).asJsonObject
        val content = Base64.getDecoder().decode(file.str("content"))
        val permissions = fromJson(parseJson(String(content, Charsets.UTF_8)).asJsonObject)
        permissions.takeIf {
            it.cloudId == cloudId && SigningKey.verify(cloudId, PURPOSE, content, it.creator.key, file.str("signature")!!)
        }
    } catch (_: Exception) {
        null
    }

    private fun toJson(p: WorldPermissions) = JsonObject().apply {
        addProperty("cloudId", p.cloudId)
        addProperty("revision", p.revision)
        add("creator", player(p.creator.uuid, p.creator.name, p.creator.key))
        val members = JsonArray()
        for (member in p.members) {
            members.add(
                player(member.uuid, member.name, member.key).apply {
                    val ids = JsonArray()
                    for (permission in Permission.values()) {
                        if (permission in member.permissions) ids.add(com.google.gson.JsonPrimitive(permission.id))
                    }
                    add("permissions", ids)
                },
            )
        }
        add("members", members)
    }

    private fun player(uuid: UUID, name: String, key: String?) = JsonObject().apply {
        addProperty("uuid", uuid.toString())
        addProperty("name", name)
        if (key != null) addProperty("key", key)
    }

    private fun fromJson(o: JsonObject): WorldPermissions {
        val creator = o.obj("creator")!!
        return WorldPermissions(
            cloudId = o.str("cloudId")!!,
            revision = o.get("revision").asLong,
            creator = Creator(UUID.fromString(creator.str("uuid")), creator.str("name")!!, creator.str("key")!!),
            members = o.arr("members")!!.map { it.asJsonObject }.take(WorldPermissions.MAX_MEMBERS).map { m ->
                Member(
                    uuid = UUID.fromString(m.str("uuid")),
                    name = m.str("name")!!,
                    permissions = m.arr("permissions")!!.mapNotNull { Permission.byId(it.asString) }.toSet(),
                    key = m.str("key"),
                )
            },
        )
    }
}
