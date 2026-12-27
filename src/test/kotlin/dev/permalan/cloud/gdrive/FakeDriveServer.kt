// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * In-memory fake of the subset of the Google Drive v3 REST and upload APIs used by [DriveBackend].
 *
 * Endpoints (all under one ephemeral port on 127.0.0.1):
 *  - `GET /drive/v3/files` (q filter, orderBy=createdTime, pageToken/nextPageToken pagination),
 *  - `POST /drive/v3/files` (JSON metadata create),
 *  - `GET /drive/v3/files/<id>` (metadata, or `alt=media` with Range support),
 *  - `PATCH /drive/v3/files/<id>` (metadata-only: merges `appProperties` and bumps the version),
 *  - `GET|POST /drive/v3/files/<id>/permissions`, `DELETE /drive/v3/files/<id>/permissions/<pid>`,
 *  - `DELETE /drive/v3/files/<id>`,
 *  - `GET /drive/v3/about` (storageQuota),
 *  - `POST|PATCH /upload/drive/v3/files[/<id>]` (media, multipart and resumable uploads),
 *  - `PUT /upload-session/<sid>` (resumable chunks; 308 while incomplete, 200 with metadata at the end).
 *
 * Every request requires `Authorization: Bearer <token>`; versions are a global counter bumped on
 * every content or metadata change, rendered as a string like Drive does for int64 fields. Files
 * are returned oldest-first when `orderBy=createdTime` is asked for, and pagination is cut to
 * [pageSize] entries per page so tests exercise `pageToken`.
 */
class FakeDriveServer : AutoCloseable {

    companion object {
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
    }

    private data class Entry(
        val id: String,
        var name: String,
        var mimeType: String,
        var parents: MutableList<String>,
        val createdOrder: Long,
        var bytes: ByteArray,
        var version: Long,
        var appProperties: Map<String, String>,
        var trashed: Boolean = false,
        var bumpPending: Boolean = false,
    )

    private data class Permission(
        val id: String,
        val role: String,
        val type: String,
        val emailAddress: String?,
    )

    private class UploadSession(
        val targetId: String?,
        val metadata: JsonObject,
        val fields: String?,
    ) {
        val buffer = ByteArrayOutputStream()
    }

    private data class Spec(
        val status: Int,
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
        val contentType: String = "application/json",
    )

    private data class ListFilter(
        val parentId: String?,
        val name: String?,
        val mimeType: String?,
        val mimeTypeNot: String?,
        val trashed: Boolean?,
    )

    private val lock = Any()
    private val entries = ArrayList<Entry>()
    private val permissions = HashMap<String, MutableList<Permission>>()
    private val sessions = HashMap<String, UploadSession>()
    private val idCounter = AtomicLong(0)
    private val versionCounter = AtomicLong(0)
    private val orderCounter = AtomicLong(0)
    private var olderCounter = 0L
    private val sessionCounter = AtomicLong(0)
    private val permissionCounter = AtomicLong(0)
    private val forcedFailures = ArrayDeque<Int>()
    private val requestLog = CopyOnWriteArrayList<String>()

    /** Entries per `files.list` page. */
    @Volatile var pageSize: Int = 2

    /** Drive storage limit in bytes; null omits `limit` from `about` (unlimited). */
    @Volatile var totalQuota: Long? = 1_000_000_000L

    /** Access token value that will be rejected once with 401 (e.g. "at-1"). */
    @Volatile var rejectOnceToken: String? = null

    /**
     * When true, every write of a file (multipart or resumable create/update with media) marks it so
     * that the NEXT metadata read of that file (a `GET files/<id>` or a `files.list` page that includes
     * it) first bumps its `version` by 1 with no content change, like Drive's delayed version bump after
     * a write. Default false keeps the old behaviour (version only changes on writes).
     */
    @Volatile var bumpVersionAfterWrite: Boolean = false

    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "fake-drive").apply { isDaemon = true }
    }
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"
    val apiBase: String get() = "$baseUrl/drive/v3"
    val uploadBase: String get() = "$baseUrl/upload/drive/v3"

    val requests: List<String> get() = requestLog.toList()

    init {
        server.executor = executor
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }

    // ---------------------------------------------------------------- test controls / inspection

    /** The next [count] requests fail with [status] (e.g. 429 or 503). */
    fun failNextRequests(status: Int, count: Int = 1) {
        synchronized(lock) { repeat(count) { forcedFailures.addLast(status) } }
    }

    /** Bytes of the oldest live file named [name]. */
    fun storedBytes(name: String): ByteArray? = synchronized(lock) {
        oldestFileNamedLocked(name)?.bytes?.copyOf()
    }

    /** Version string of the oldest live file named [name]. */
    fun versionOf(name: String): String? = synchronized(lock) {
        oldestFileNamedLocked(name)?.version?.toString()
    }

    fun fileCountNamed(name: String): Int = synchronized(lock) {
        entries.count { !it.trashed && it.mimeType != FOLDER_MIME && it.name == name }
    }

    fun folderCountNamed(name: String): Int = synchronized(lock) {
        entries.count { !it.trashed && it.mimeType == FOLDER_MIME && it.name == name }
    }

    /** Value of one appProperties entry of the oldest live file named [name], or null. */
    fun appPropertyOf(name: String, key: String): String? = synchronized(lock) {
        oldestFileNamedLocked(name)?.appProperties?.get(key)
    }

    /**
     * Acts like another writer changing the file metadata: replaces appProperties and bumps the
     * version. Returns the new version string, or null when the file does not exist.
     */
    fun setAppProperties(name: String, props: Map<String, String>): String? {
        synchronized(lock) {
            val entry = oldestFileNamedLocked(name) ?: return null
            entry.appProperties = props.toMap()
            entry.version = versionCounter.incrementAndGet()
            return entry.version.toString()
        }
    }

    /**
     * Bumps only the file's version, like Drive does asynchronously after a write without touching
     * `appProperties`. Returns the new version string, or null when the file does not exist.
     */
    fun bumpVersionOnly(name: String): String? {
        synchronized(lock) {
            val entry = oldestFileNamedLocked(name) ?: return null
            entry.version = versionCounter.incrementAndGet()
            return entry.version.toString()
        }
    }

    /**
     * Injects a file that is older (by createdTime) than every existing entry, as if a concurrent
     * writer had created it before the caller's own create reached Drive's listing.
     */
    fun insertOlderFile(folderName: String, fileName: String, bytes: ByteArray): String = synchronized(lock) {
        val parentId = if (folderName.isEmpty()) "root" else oldestFolderNamedLocked(folderName)?.id ?: "root"
        val entry = createEntryLocked(
            name = fileName,
            mimeType = "application/octet-stream",
            parents = listOf(parentId),
            bytes = bytes.copyOf(),
            appProperties = emptyMap(),
            order = --olderCounter,
        )
        entry.id
    }

    private fun oldestFileNamedLocked(name: String): Entry? =
        entries.filter { !it.trashed && it.mimeType != FOLDER_MIME && it.name == name }
            .minByOrNull { it.createdOrder }

    private fun oldestFolderNamedLocked(name: String): Entry? =
        entries.filter { !it.trashed && it.mimeType == FOLDER_MIME && it.name == name }
            .minByOrNull { it.createdOrder }

    // ---------------------------------------------------------------- request dispatch

    private fun handle(exchange: HttpExchange) {
        try {
            exchange.responseHeaders.set(
                "Date",
                DateTimeFormatter.RFC_1123_DATE_TIME.format(OffsetDateTime.now(ZoneOffset.UTC)),
            )
            val method = exchange.requestMethod
            val path = exchange.requestURI.path ?: "/"
            val params = parseQuery(exchange.requestURI.rawQuery)
            val rawBody = exchange.requestBody.use { it.readAllBytes() }
            requestLog.add("$method $path")

            val auth = exchange.requestHeaders.getFirst("Authorization")
            val token = auth?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()
            if (token.isNullOrEmpty()) {
                sendSpec(exchange, errorSpec(401, "Invalid Credentials"))
                return
            }
            val rejected = synchronized(lock) {
                if (rejectOnceToken != null && rejectOnceToken == token) {
                    rejectOnceToken = null
                    true
                } else {
                    false
                }
            }
            if (rejected) {
                sendSpec(exchange, errorSpec(401, "Invalid Credentials"))
                return
            }
            val forced = synchronized(lock) {
                if (forcedFailures.isEmpty()) null else forcedFailures.removeFirst()
            }
            if (forced != null) {
                sendSpec(exchange, errorSpec(forced, "forced failure"))
                return
            }

            val spec: Spec = when {
                path == "/drive/v3/files" && method == "GET" -> handleList(params)
                path == "/drive/v3/files" && method == "POST" -> handleCreateMetadata(params, rawBody)
                path.startsWith("/drive/v3/files/") && path.endsWith("/permissions") && method == "GET" ->
                    handleListPermissions(path, params)
                path.startsWith("/drive/v3/files/") && path.endsWith("/permissions") && method == "POST" ->
                    handleCreatePermission(path, params, rawBody)
                path.startsWith("/drive/v3/files/") && path.contains("/permissions/") && method == "DELETE" ->
                    handleDeletePermission(path)
                path.startsWith("/drive/v3/files/") -> {
                    val id = path.removePrefix("/drive/v3/files/")
                    when {
                        method == "GET" && params["alt"] == "media" ->
                            handleMedia(id, exchange.requestHeaders.getFirst("Range"))
                        method == "GET" -> handleGetMetadata(id, params["fields"])
                        method == "PATCH" -> handlePatchMetadata(id, params["fields"], rawBody)
                        method == "DELETE" -> handleDelete(id)
                        else -> errorSpec(405, "Method Not Allowed")
                    }
                }
                path == "/drive/v3/about" && method == "GET" -> handleAbout()
                path == "/upload/drive/v3/files" && method == "POST" ->
                    handleUploadNew(params, rawBody, exchange.requestHeaders.getFirst("Content-Type"))
                path.startsWith("/upload/drive/v3/files/") && (method == "PATCH" || method == "POST") ->
                    handleUploadExisting(
                        path.removePrefix("/upload/drive/v3/files/"),
                        params,
                        rawBody,
                        exchange.requestHeaders.getFirst("Content-Type"),
                    )
                path.startsWith("/upload-session/") && method == "PUT" ->
                    handleSessionPut(
                        path.removePrefix("/upload-session/"),
                        exchange.requestHeaders.getFirst("Content-Range"),
                        rawBody,
                    )
                else -> errorSpec(404, "Not Found")
            }
            sendSpec(exchange, spec)
        } catch (e: Throwable) {
            System.err.println("FakeDriveServer error: ${e.javaClass.simpleName}: ${e.message}")
            runCatching { sendSpec(exchange, errorSpec(500, "server_error")) }
        } finally {
            runCatching { exchange.close() }
        }
    }

    // ---------------------------------------------------------------- metadata / listing

    private fun handleList(params: Map<String, String>): Spec {
        val filter = parseFilter(params["q"])
        val offset = params["pageToken"]?.removePrefix("pt-")?.toIntOrNull() ?: 0
        val size = pageSize.coerceAtLeast(1)
        val (page, next) = synchronized(lock) {
            val matching = entries.filter { matches(it, filter) }.sortedBy { it.createdOrder }
            val slice = matching.drop(offset).take(size)
            val token = if (offset + slice.size < matching.size) "pt-${offset + slice.size}" else null
            Pair(slice.map { bumpOnMetadataReadLocked(it); fileJson(it) }, token)
        }
        val json = JsonObject()
        val files = JsonArray()
        page.forEach { files.add(it) }
        json.add("files", files)
        if (next != null) json.addProperty("nextPageToken", next)
        return jsonSpec(200, filterFields(json, params["fields"]))
    }

    private fun handleCreateMetadata(params: Map<String, String>, rawBody: ByteArray): Spec {
        val metadata = parseJsonObject(rawBody)
        val entry = synchronized(lock) { entryFromMetadataLocked(metadata, ByteArray(0)) }
        return jsonSpec(200, filterFields(fileJson(entry), params["fields"]))
    }

    private fun handleGetMetadata(id: String, fields: String?): Spec = synchronized(lock) {
        val entry = entries.find { it.id == id }
        if (entry == null) {
            errorSpec(404, "File not found: $id")
        } else {
            bumpOnMetadataReadLocked(entry)
            jsonSpec(200, filterFields(fileJson(entry), fields))
        }
    }

    /** Metadata-only PATCH: merges the body's `appProperties` into the entry and bumps the version. */
    private fun handlePatchMetadata(id: String, fields: String?, rawBody: ByteArray): Spec {
        val metadata = parseJsonObject(rawBody)
        synchronized(lock) {
            val entry = entries.find { it.id == id } ?: return errorSpec(404, "File not found: $id")
            if (metadata.has("appProperties")) {
                entry.appProperties = entry.appProperties + appPropertiesOf(metadata)
            }
            entry.version = versionCounter.incrementAndGet()
            return jsonSpec(200, filterFields(fileJson(entry), fields))
        }
    }

    private fun handleDelete(id: String): Spec = synchronized(lock) {
        val removed = entries.removeAll { it.id == id }
        if (removed) {
            permissions.remove(id)
            Spec(204)
        } else {
            errorSpec(404, "File not found: $id")
        }
    }

    // ---------------------------------------------------------------- permissions

    private fun handleListPermissions(path: String, params: Map<String, String>): Spec {
        val id = path.removePrefix("/drive/v3/files/").removeSuffix("/permissions")
        synchronized(lock) {
            if (entries.none { it.id == id }) return errorSpec(404, "File not found: $id")
            val array = JsonArray()
            permissions[id].orEmpty().forEach { array.add(permissionJson(it)) }
            val json = JsonObject().apply { add("permissions", array) }
            return jsonSpec(200, filterFields(json, params["fields"]))
        }
    }

    private fun handleCreatePermission(path: String, params: Map<String, String>, rawBody: ByteArray): Spec {
        val id = path.removePrefix("/drive/v3/files/").removeSuffix("/permissions")
        val metadata = parseJsonObject(rawBody)
        synchronized(lock) {
            if (entries.none { it.id == id }) return errorSpec(404, "File not found: $id")
            val type = metadata.get("type")?.takeIf { it.isJsonPrimitive }?.asString ?: "user"
            val role = metadata.get("role")?.takeIf { it.isJsonPrimitive }?.asString ?: "reader"
            val email = metadata.get("emailAddress")?.takeIf { it.isJsonPrimitive }?.asString
            val permission = Permission(
                id = "perm-${permissionCounter.incrementAndGet()}",
                role = role,
                type = type,
                emailAddress = email,
            )
            permissions.getOrPut(id) { ArrayList() }.add(permission)
            return jsonSpec(200, filterFields(permissionJson(permission), params["fields"]))
        }
    }

    private fun handleDeletePermission(path: String): Spec {
        val rest = path.removePrefix("/drive/v3/files/")
        val id = rest.substringBefore("/permissions/")
        val permissionId = rest.substringAfter("/permissions/")
        synchronized(lock) {
            if (entries.none { it.id == id }) return errorSpec(404, "File not found: $id")
            val removed = permissions[id]?.removeAll { it.id == permissionId } ?: false
            return if (removed) Spec(204) else errorSpec(404, "Permission not found: $permissionId")
        }
    }

    private fun permissionJson(permission: Permission): JsonObject = JsonObject().apply {
        addProperty("id", permission.id)
        addProperty("type", permission.type)
        addProperty("role", permission.role)
        permission.emailAddress?.let { addProperty("emailAddress", it) }
    }

    private fun handleAbout(): Spec = synchronized(lock) {
        val used = entries.filter { !it.trashed && it.mimeType != FOLDER_MIME }.sumOf { it.bytes.size.toLong() }
        val quota = JsonObject()
        totalQuota?.let { quota.addProperty("limit", it.toString()) }
        quota.addProperty("usage", used.toString())
        val json = JsonObject().apply { add("storageQuota", quota) }
        jsonSpec(200, json)
    }

    // ---------------------------------------------------------------- media

    private fun handleMedia(id: String, rangeHeader: String?): Spec {
        val bytes = synchronized(lock) { entries.find { it.id == id }?.bytes }
            ?: return errorSpec(404, "File not found: $id")
        val range = parseRange(rangeHeader)
            ?: return Spec(200, bytes, contentType = "application/octet-stream")
        val (start, requestedEnd) = range
        if (start < 0 || start >= bytes.size.toLong()) return errorSpec(416, "Range not satisfiable")
        val actualEnd = minOf(requestedEnd, bytes.size.toLong() - 1).toInt()
        val slice = bytes.copyOfRange(start.toInt(), actualEnd + 1)
        return Spec(
            206,
            slice,
            headers = mapOf("Content-Range" to "bytes $start-$actualEnd/${bytes.size}"),
            contentType = "application/octet-stream",
        )
    }

    /** Parses "bytes=start-end" (inclusive). Returns null when absent or malformed. */
    private fun parseRange(header: String?): Pair<Long, Long>? {
        if (header == null) return null
        val trimmed = header.trim()
        if (!trimmed.startsWith("bytes=")) return null
        val spec = trimmed.removePrefix("bytes=").substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val start = spec.substring(0, dash).toLongOrNull() ?: return null
        val endText = spec.substring(dash + 1)
        val end = if (endText.isEmpty()) Long.MAX_VALUE else endText.toLongOrNull() ?: return null
        if (end < start) return null
        return Pair(start, end)
    }

    // ---------------------------------------------------------------- uploads

    private fun handleUploadNew(params: Map<String, String>, body: ByteArray, contentType: String?): Spec =
        when (params["uploadType"]) {
            "multipart" -> {
                val (metadata, media) = parseMultipart(contentType, body)
                val entry = synchronized(lock) {
                    entryFromMetadataLocked(metadata, media).also { markWrittenLocked(it) }
                }
                jsonSpec(200, filterFields(fileJson(entry), params["fields"]))
            }
            "resumable" -> startResumable(null, params["fields"], body)
            else -> errorSpec(400, "unsupported uploadType")
        }

    private fun handleUploadExisting(
        id: String,
        params: Map<String, String>,
        body: ByteArray,
        contentType: String?,
    ): Spec {
        return when (params["uploadType"]) {
            "media" -> synchronized(lock) {
                val entry = entries.find { it.id == id } ?: return errorSpec(404, "File not found: $id")
                entry.bytes = body
                entry.version = versionCounter.incrementAndGet()
                jsonSpec(200, filterFields(fileJson(entry), params["fields"]))
            }
            "multipart" -> {
                val (metadata, media) = parseMultipart(contentType, body)
                synchronized(lock) {
                    val entry = entries.find { it.id == id } ?: return errorSpec(404, "File not found: $id")
                    applyPatchLocked(entry, metadata, media, replaceBytes = true)
                    markWrittenLocked(entry)
                    jsonSpec(200, filterFields(fileJson(entry), params["fields"]))
                }
            }
            "resumable" -> {
                val missing = synchronized(lock) { entries.none { it.id == id } }
                if (missing) return errorSpec(404, "File not found: $id")
                startResumable(id, params["fields"], body)
            }
            else -> errorSpec(400, "unsupported uploadType")
        }
    }

    private fun startResumable(targetId: String?, fields: String?, body: ByteArray): Spec {
        val metadata = if (body.isEmpty()) JsonObject() else parseJsonObject(body)
        val sid = "s-${sessionCounter.incrementAndGet()}"
        synchronized(lock) { sessions[sid] = UploadSession(targetId, metadata, fields) }
        return Spec(
            200,
            headers = mapOf("Location" to "$baseUrl/upload-session/$sid"),
        )
    }

    private fun handleSessionPut(sid: String, contentRange: String?, body: ByteArray): Spec {
        val range = parseContentRange(contentRange) ?: return errorSpec(400, "missing Content-Range")
        val (start, end, total) = range
        synchronized(lock) {
            val session = sessions[sid] ?: return errorSpec(404, "Unknown upload session: $sid")
            if (start != session.buffer.size().toLong()) return errorSpec(400, "Bad range start $start")
            if (end - start + 1L != body.size.toLong()) return errorSpec(400, "Bad range length")
            if (total <= 0L || end >= total) return errorSpec(400, "Bad total")
            session.buffer.write(body)
            if (end == total - 1L) {
                sessions.remove(sid)
                val full = session.buffer.toByteArray()
                val entry: Entry? = if (session.targetId == null) {
                    entryFromMetadataLocked(session.metadata, full)
                } else {
                    val existing = entries.find { it.id == session.targetId }
                    if (existing == null) {
                        null
                    } else {
                        applyPatchLocked(existing, session.metadata, full, replaceBytes = true)
                        existing
                    }
                }
                if (entry == null) return errorSpec(404, "File not found: ${session.targetId}")
                markWrittenLocked(entry)
                return jsonSpec(200, filterFields(fileJson(entry), session.fields))
            }
            val size = session.buffer.size()
            val rangeHeader = if (size > 0) "bytes=0-${size - 1}" else "bytes=0-0"
            return Spec(308, headers = mapOf("Range" to rangeHeader))
        }
    }

    private fun parseContentRange(header: String?): Triple<Long, Long, Long>? {
        if (header == null) return null
        val match = Regex("""bytes (\d+)-(\d+)/(\d+)""").find(header.trim()) ?: return null
        return Triple(match.groupValues[1].toLong(), match.groupValues[2].toLong(), match.groupValues[3].toLong())
    }

    // ---------------------------------------------------------------- entry helpers (lock held)

    private fun createEntryLocked(
        name: String,
        mimeType: String,
        parents: List<String>,
        bytes: ByteArray,
        appProperties: Map<String, String>,
        order: Long? = null,
    ): Entry {
        val entry = Entry(
            id = "id-${idCounter.incrementAndGet()}",
            name = name,
            mimeType = mimeType,
            parents = parents.toMutableList(),
            createdOrder = order ?: orderCounter.incrementAndGet(),
            bytes = bytes,
            version = versionCounter.incrementAndGet(),
            appProperties = appProperties.toMap(),
        )
        entries.add(entry)
        return entry
    }

    private fun entryFromMetadataLocked(metadata: JsonObject, bytes: ByteArray): Entry {
        val name = metadata.get("name")?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw IllegalArgumentException("missing name")
        val mimeType = metadata.get("mimeType")?.takeIf { it.isJsonPrimitive }?.asString
            ?: "application/octet-stream"
        val parents = metadata.getAsJsonArray("parents")
            ?.mapNotNull { if (it.isJsonPrimitive) it.asString else null }
            ?: listOf("root")
        return createEntryLocked(name, mimeType, parents, bytes, appPropertiesOf(metadata))
    }

    /** Marks a just-written entry so its next metadata read bumps the version (see [bumpVersionAfterWrite]). */
    private fun markWrittenLocked(entry: Entry) {
        if (bumpVersionAfterWrite) entry.bumpPending = true
    }

    /** Applies a pending delayed version bump before rendering metadata (lock held). */
    private fun bumpOnMetadataReadLocked(entry: Entry) {
        if (entry.bumpPending) {
            entry.bumpPending = false
            entry.version = versionCounter.incrementAndGet()
        }
    }

    private fun applyPatchLocked(entry: Entry, metadata: JsonObject, media: ByteArray?, replaceBytes: Boolean) {
        if (metadata.has("name")) {
            metadata.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.name = it }
        }
        if (metadata.has("parents")) {
            val parents = metadata.getAsJsonArray("parents")
                ?.mapNotNull { if (it.isJsonPrimitive) it.asString else null }
            if (parents != null) entry.parents = parents.toMutableList()
        }
        if (metadata.has("appProperties")) {
            entry.appProperties = appPropertiesOf(metadata)
        }
        if (replaceBytes && media != null) {
            entry.bytes = media
        }
        entry.version = versionCounter.incrementAndGet()
    }

    private fun appPropertiesOf(metadata: JsonObject): Map<String, String> {
        val raw = metadata.get("appProperties")
        if (raw == null || !raw.isJsonObject) return emptyMap()
        val out = HashMap<String, String>()
        for ((key, value) in raw.asJsonObject.entrySet()) {
            if (value != null && value.isJsonPrimitive) out[key] = value.asString
        }
        return out
    }

    private fun fileJson(entry: Entry): JsonObject = JsonObject().apply {
        addProperty("id", entry.id)
        addProperty("name", entry.name)
        addProperty("mimeType", entry.mimeType)
        add("parents", JsonArray().apply { entry.parents.forEach { add(it) } })
        addProperty("size", entry.bytes.size.toString())
        addProperty("version", entry.version.toString())
        addProperty("createdTime", createdTimeOf(entry.createdOrder))
        addProperty("trashed", entry.trashed)
        if (entry.appProperties.isNotEmpty()) {
            add("appProperties", JsonObject().apply {
                entry.appProperties.forEach { (key, value) -> addProperty(key, value) }
            })
        }
    }

    private fun createdTimeOf(order: Long): String =
        DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(1_700_000_000_000L + order * 1_000L))

    // ---------------------------------------------------------------- fields= selection

    private class FieldSpec(val name: String, val children: List<FieldSpec>?)

    /**
     * Applies a Drive `fields` selection to [json]: a comma list of top-level names, each optionally
     * followed by one level of `name(sub,sub)` selecting keys inside an object value or inside every
     * object of an array value. Keys absent from [json] are never added; a null or blank [fields]
     * returns [json] unchanged (all fields, like Drive's default metadata response).
     */
    internal fun filterFields(json: JsonObject, fields: String?): JsonObject {
        val spec = fields?.takeIf { it.isNotBlank() } ?: return json
        return selectFields(json, parseFieldSpecs(spec))
    }

    private fun selectFields(json: JsonObject, specs: List<FieldSpec>): JsonObject {
        val out = JsonObject()
        for (spec in specs) {
            val value = json.get(spec.name) ?: continue
            when {
                spec.children == null -> out.add(spec.name, value)
                value.isJsonArray -> {
                    val filtered = JsonArray()
                    for (element in value.asJsonArray) {
                        filtered.add(
                            if (element.isJsonObject) selectFields(element.asJsonObject, spec.children) else element,
                        )
                    }
                    out.add(spec.name, filtered)
                }
                value.isJsonObject -> out.add(spec.name, selectFields(value.asJsonObject, spec.children))
                else -> out.add(spec.name, value)
            }
        }
        return out
    }

    private fun parseFieldSpecs(text: String): List<FieldSpec> {
        val out = ArrayList<FieldSpec>()
        var i = 0
        val n = text.length
        while (i < n) {
            while (i < n && (text[i] == ',' || text[i].isWhitespace())) i++
            if (i >= n) break
            val nameStart = i
            while (i < n && text[i] != ',' && text[i] != '(' && !text[i].isWhitespace()) i++
            val name = text.substring(nameStart, i)
            while (i < n && text[i].isWhitespace()) i++
            var children: List<FieldSpec>? = null
            if (i < n && text[i] == '(') {
                var depth = 1
                val childStart = i + 1
                i++
                while (i < n && depth > 0) {
                    if (text[i] == '(') depth++
                    if (text[i] == ')') depth--
                    if (depth > 0) i++
                }
                val childText = text.substring(childStart, minOf(i, n))
                if (i < n && text[i] == ')') i++
                children = parseFieldSpecs(childText)
            }
            if (name.isNotEmpty()) out.add(FieldSpec(name, children))
        }
        return out
    }

    // ---------------------------------------------------------------- q filter parsing

    private fun parseFilter(q: String?): ListFilter {
        if (q.isNullOrBlank()) return ListFilter(null, null, null, null, null)
        val parent = Regex("""'((?:\\.|[^'\\])*)' in parents""")
            .find(q)?.groupValues?.get(1)?.let { unescapeQuery(it) }
        val name = Regex("""name='((?:\\.|[^'\\])*)'""")
            .find(q)?.groupValues?.get(1)?.let { unescapeQuery(it) }
        val mimeTypeNot = Regex("""mimeType!='([^']*)'""").find(q)?.groupValues?.get(1)
        val mimeType = if (mimeTypeNot != null) null else Regex("""mimeType='([^']*)'""").find(q)?.groupValues?.get(1)
        val trashed = when {
            q.contains("trashed=true") -> true
            q.contains("trashed=false") -> false
            else -> null
        }
        return ListFilter(parent, name, mimeType, mimeTypeNot, trashed)
    }

    private fun unescapeQuery(text: String): String {
        if (text.indexOf('\\') < 0) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                out.append(text[i + 1])
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private fun matches(entry: Entry, filter: ListFilter): Boolean {
        if (entry.trashed) return false
        if (filter.trashed == true) return false
        if (filter.parentId != null && !entry.parents.contains(filter.parentId)) return false
        if (filter.name != null && entry.name != filter.name) return false
        if (filter.mimeType != null && entry.mimeType != filter.mimeType) return false
        if (filter.mimeTypeNot != null && entry.mimeType == filter.mimeTypeNot) return false
        return true
    }

    // ---------------------------------------------------------------- multipart / http helpers

    private fun parseMultipart(contentType: String?, body: ByteArray): Pair<JsonObject, ByteArray> {
        val boundary = contentType
            ?.let { Regex("""boundary=("[^"]+"|[^;\s]+)""").find(it)?.groupValues?.get(1)?.trim('"') }
            ?: throw IllegalArgumentException("missing multipart boundary")
        val delim = "--$boundary".toByteArray(StandardCharsets.US_ASCII)
        var pos = indexOfBytes(body, delim, 0)
        if (pos < 0) throw IllegalArgumentException("missing first boundary")
        var metadata: JsonObject? = null
        var media = ByteArray(0)
        while (pos >= 0) {
            var p = pos + delim.size
            if (p + 2 <= body.size &&
                body[p] == '-'.code.toByte() && body[p + 1] == '-'.code.toByte()
            ) {
                break
            }
            if (p + 2 <= body.size &&
                body[p] == '\r'.code.toByte() && body[p + 1] == '\n'.code.toByte()
            ) {
                p += 2
            }
            val headerEnd = indexOfBytes(body, "\r\n\r\n".toByteArray(StandardCharsets.US_ASCII), p)
            if (headerEnd < 0) throw IllegalArgumentException("bad part headers")
            val headers = String(body, p, headerEnd - p, StandardCharsets.UTF_8)
            val dataStart = headerEnd + 4
            val nextBoundary = indexOfBytes(body, "\r\n--$boundary".toByteArray(StandardCharsets.US_ASCII), dataStart)
            if (nextBoundary < 0) throw IllegalArgumentException("missing closing boundary")
            val partBytes = body.copyOfRange(dataStart, nextBoundary)
            if (headers.contains("application/json", ignoreCase = true)) {
                val element = JsonParser.parseString(String(partBytes, StandardCharsets.UTF_8))
                metadata = if (element.isJsonObject) element.asJsonObject else JsonObject()
            } else {
                media = partBytes
            }
            pos = nextBoundary + 2
        }
        return Pair(metadata ?: JsonObject(), media)
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, from: Int): Int {
        if (needle.isEmpty()) return from
        val limit = haystack.size - needle.size
        var i = from.coerceAtLeast(0)
        outer@ while (i <= limit) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    i++
                    continue@outer
                }
            }
            return i
        }
        return -1
    }

    private fun parseQuery(raw: String?): Map<String, String> {
        val out = HashMap<String, String>()
        if (raw.isNullOrEmpty()) return out
        for (part in raw.split('&')) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            val key = if (idx >= 0) part.substring(0, idx) else part
            val value = if (idx >= 0) part.substring(idx + 1) else ""
            out[URLDecoder.decode(key, StandardCharsets.UTF_8)] = URLDecoder.decode(value, StandardCharsets.UTF_8)
        }
        return out
    }

    private fun parseJsonObject(raw: ByteArray): JsonObject {
        val text = String(raw, StandardCharsets.UTF_8).trim()
        if (text.isEmpty() || text == "null") return JsonObject()
        val element = JsonParser.parseString(text)
        return if (element.isJsonObject) element.asJsonObject else JsonObject()
    }

    private fun jsonSpec(status: Int, json: JsonObject): Spec =
        Spec(status, json.toString().toByteArray(StandardCharsets.UTF_8))

    private fun errorSpec(status: Int, message: String): Spec {
        val json = JsonObject().apply {
            add("error", JsonObject().apply {
                addProperty("code", status)
                addProperty("message", message)
            })
        }
        return jsonSpec(status, json)
    }

    private fun sendSpec(exchange: HttpExchange, spec: Spec) {
        for ((key, value) in spec.headers) exchange.responseHeaders.set(key, value)
        exchange.responseHeaders.set("Content-Type", spec.contentType)
        if (spec.body.isEmpty()) {
            exchange.sendResponseHeaders(spec.status, -1)
        } else {
            exchange.sendResponseHeaders(spec.status, spec.body.size.toLong())
            exchange.responseBody.use { out -> out.write(spec.body) }
        }
        exchange.close()
    }
}
