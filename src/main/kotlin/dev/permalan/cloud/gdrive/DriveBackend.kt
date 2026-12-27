// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.Quota
import dev.permalan.cloud.RemoteFile
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.Versioned
import dev.permalan.cloud.copyReporting
import dev.hopline.util.arr
import dev.permalan.util.bool
import dev.hopline.util.obj
import dev.hopline.util.str
import dev.permalan.util.parseJson
import dev.permalan.util.readUpTo
import dev.permalan.util.strLenient
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * [StorageBackend] over the Google Drive v3 REST API, with the `drive.file` scope.
 *
 * Layout (identical to the Apps Script bridge, so a world can later be served by that bridge): a
 * folder named [ROOT_NAME] in My Drive root; a path `a/b/c.json` is folder `a` -> folder `b` ->
 * file `c.json` under it. The account's `appKey` is the root folder id (blank: find or create it).
 *
 * Drive v3 has no conditional writes (no If-Match/ETags), so [writeIfMatch] implements
 * compare-and-set itself. It reads the file's `version` and writes only when the version matches,
 * tagging the write with a random per-call nonce in `appProperties.plw`, then waits [settleMs] and
 * re-reads. Two writers that read the same version may both send a write; the later write wins,
 * and the earlier one sees a foreign nonce after the settle delay and reports a conflict instead
 * of success. A create-if-absent verifies after the settle delay that its new file is the oldest
 * same-name file in the folder, deleting itself and reporting a conflict otherwise.
 *
 * Access tokens come from [tokens] (refreshed through PermaLAN's broker). A 401 forces one refresh
 * and retries the request; 429 and 5xx responses are retried with 0.5/1/2/4 s backoff (through
 * [sleeper]). Tokens are never logged, and a [DriveAuthException] from [tokens] propagates
 * unchanged so callers can classify broker failures.
 */
class DriveBackend(
    /** Drive id of the PermaLAN root folder (the account's appKey); blank = find or create it. */
    rootFolderId: String,
    private val tokens: DriveTokenSource,
    private val http: HttpClient = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(20))
        .build(),
    private val apiBase: String = "https://www.googleapis.com/drive/v3",
    private val uploadBase: String = "https://www.googleapis.com/upload/drive/v3",
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val settleMs: Long = 2_000,
) : StorageBackend {

    override val id: String get() = "gdrive"
    override val maxBlobBytes: Long = 32L shl 20
    override val uploadParallelism: Int = 4

    private val configuredRootId: String = rootFolderId.trim()
    private val apiRoot: String = apiBase.trimEnd('/')
    private val uploadRoot: String = uploadBase.trimEnd('/')
    private val gson: Gson = Gson()
    private val random = SecureRandom()

    private val rootLock = Any()
    @Volatile private var cachedRootId: String? = null
    private val folderIds = ConcurrentHashMap<String, String>()
    private val folderLocks = ConcurrentHashMap<String, Any>()
    private val fileIds = ConcurrentHashMap<String, String>()

    @Volatile private var skewMillis: Long = 0L
    @Volatile private var hasClockSample: Boolean = false

    private data class DriveFile(
        val id: String,
        val name: String = "",
        val size: Long = 0L,
        val version: String = "",
        val createdTime: String = "",
        val appProperties: Map<String, String> = emptyMap(),
        val mimeType: String = "",
        val trashed: Boolean = false,
    )

    /** The root folder id (after find/create). */
    fun rootId(): String {
        cachedRootId?.let { return it }
        synchronized(rootLock) {
            cachedRootId?.let { return it }
            val resolved = if (configuredRootId.isNotEmpty()) configuredRootId else findOrCreateRoot()
            cachedRootId = resolved
            return resolved
        }
    }

    // ---------------------------------------------------------------- folders

    private fun findOrCreateRoot(): String {
        val query = "name='$ROOT_NAME' and mimeType='$FOLDER_MIME' and 'root' in parents and trashed=false"
        val existing = listFiles(query, "files(id,createdTime)", orderBy = "createdTime", what = "root lookup")
        existing.firstOrNull()?.let { element ->
            val id = parseFile(element)?.id
            if (!id.isNullOrEmpty()) return id
            throw IOException("Drive root lookup: missing id")
        }
        val metadata = JsonObject().apply {
            addProperty("name", ROOT_NAME)
            addProperty("mimeType", FOLDER_MIME)
            add("parents", gson.toJsonTree(listOf("root")))
        }
        return createMetadata(metadata, "root create")
    }

    /**
     * Drive id for a relative folder path (empty = root), or null when [create] is false and a
     * folder is missing. Folder creation is guarded by a per-path lock so one JVM never creates
     * two folders with the same path.
     */
    private fun folderId(dirs: List<String>, create: Boolean): String? {
        val root = rootId()
        if (dirs.isEmpty()) return root
        var parent = root
        val prefix = StringBuilder()
        for (dir in dirs) {
            if (prefix.isNotEmpty()) prefix.append('/')
            prefix.append(dir)
            val key = prefix.toString()
            val cached = folderIds[key]
            if (cached != null) {
                parent = cached
                continue
            }
            val found = findChildFolder(parent, dir)
            if (found != null) {
                folderIds[key] = found
                parent = found
                continue
            }
            if (!create) return null
            val lockKey = folderLocks.computeIfAbsent(key) { Any() }
            parent = synchronized(lockKey) {
                folderIds[key] ?: run {
                    val again = findChildFolder(parent, dir)
                    val created = again ?: createFolder(parent, dir)
                    folderIds[key] = created
                    created
                }
            }
        }
        return parent
    }

    private fun findChildFolder(parentId: String, name: String): String? {
        val query = "'${escapeQuery(parentId)}' in parents and name='${escapeQuery(name)}' " +
            "and mimeType='$FOLDER_MIME' and trashed=false"
        val files = listFiles(query, "files(id,createdTime)", orderBy = "createdTime", what = "folder lookup")
        for (element in files) {
            val id = parseFile(element)?.id
            if (!id.isNullOrEmpty()) return id
        }
        return null
    }

    private fun createFolder(parentId: String, name: String): String {
        val metadata = JsonObject().apply {
            addProperty("name", name)
            addProperty("mimeType", FOLDER_MIME)
            add("parents", gson.toJsonTree(listOf(parentId)))
        }
        return createMetadata(metadata, "folder create")
    }

    private fun createMetadata(metadata: JsonObject, what: String): String {
        val response = sendBytesWithRetry(what) { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files?fields=id"))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json; charset=UTF-8")
                .timeout(REQUEST_TIMEOUT)
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(metadata), StandardCharsets.UTF_8))
                .build()
        }
        if (response.statusCode() !in 200..299) throw IOException(errorMessage(what, response))
        return parseJson(response, what).str("id") ?: throw IOException("Drive $what: missing id")
    }

    // ---------------------------------------------------------------- files

    /** Looks [path] up (through the path -> id cache when possible), oldest same-name file wins. */
    private fun findFile(path: String): DriveFile? {
        val parts = splitPath(path)
        val name = parts.last()
        val normPath = parts.joinToString("/")
        val cachedId = fileIds[normPath]
        if (cachedId != null) {
            val response = sendBytesWithRetry("metadata") { token ->
                HttpRequest.newBuilder(
                    URI.create("$apiRoot/files/$cachedId?fields=id,name,size,version,createdTime,appProperties,mimeType,trashed"),
                )
                    .header("Authorization", "Bearer $token")
                    .timeout(REQUEST_TIMEOUT)
                    .GET().build()
            }
            when (response.statusCode()) {
                200 -> {
                    val file = parseFile(parseJson(response, "metadata"))
                    if (file != null && file.id == cachedId && !file.trashed) return file
                }
                404 -> fileIds.remove(normPath, cachedId)
                else -> throw IOException(errorMessage("metadata", response))
            }
        }
        val dirId = folderId(parts.dropLast(1), create = false) ?: return null
        val oldest = listByName(dirId, name).firstOrNull() ?: return null
        fileIds[normPath] = oldest.id
        return oldest
    }

    /** All live non-folder files named [name] in folder [dirId], oldest first. */
    private fun listByName(dirId: String, name: String): List<DriveFile> {
        val query = "'${escapeQuery(dirId)}' in parents and name='${escapeQuery(name)}' " +
            "and trashed=false and mimeType!='$FOLDER_MIME'"
        val files = listFiles(
            query,
            "files(id,size,version,createdTime,appProperties)",
            orderBy = "createdTime",
            what = "file lookup",
        )
        return files.mapNotNull { parseFile(it) }
    }

    private fun invalidateFile(path: String, id: String) {
        fileIds.remove(splitPath(path).joinToString("/"), id)
    }

    private fun deleteFile(id: String): Boolean {
        val response = sendBytesWithRetry("delete") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/$id"))
                .header("Authorization", "Bearer $token")
                .timeout(REQUEST_TIMEOUT)
                .DELETE()
                .build()
        }
        return when (response.statusCode()) {
            404 -> false
            in 200..299 -> true
            else -> throw IOException(errorMessage("delete", response))
        }
    }

    // ---------------------------------------------------------------- StorageBackend

    override fun readSmall(path: String): Versioned? {
        val file = findFile(path) ?: return null
        val response = sendBytesWithRetry("read") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/${file.id}?alt=media"))
                .header("Authorization", "Bearer $token")
                .timeout(REQUEST_TIMEOUT)
                .GET().build()
        }
        return when (response.statusCode()) {
            200 -> Versioned(response.body(), casToken(file))
            404 -> {
                invalidateFile(path, file.id)
                null
            }
            else -> throw IOException(errorMessage("read", response))
        }
    }

    override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
        val existing = findFile(path)
        if (expectedEtag == null) {
            if (existing != null) return CasResult.Conflict(casToken(existing))
            return createIfAbsent(path, bytes)
        }
        if (existing == null) return CasResult.Conflict(null)
        if (casToken(existing) != expectedEtag) return CasResult.Conflict(casToken(existing))
        return updateIfMatch(path, existing, bytes)
    }

    /**
     * The compare-and-set token of a file: the nonce of its last write (`appProperties.plw`), or "v:" plus its
     * `version` for a file no PermaLAN write has stamped yet. Not the bare `version`: Drive bumps it again a few
     * seconds after a write with no change, which made a write right after another one fail as a false
     * conflict (B43: the lease release right after the final head commit, leaving the lease HOSTING).
     */
    private fun casToken(file: DriveFile): String =
        file.appProperties[NONCE_PROPERTY]?.takeIf { it.isNotEmpty() } ?: "v:${file.version}"

    /** Every write carries a fresh nonce, so a later compare-and-set can use it as the token (see [casToken]). */
    private fun stampNonce(metadata: JsonObject) {
        metadata.add("appProperties", JsonObject().apply { addProperty(NONCE_PROPERTY, newNonce()) })
    }

    private fun createIfAbsent(path: String, bytes: ByteArray): CasResult {
        val parts = splitPath(path)
        val name = parts.last()
        val dirId = folderId(parts.dropLast(1), create = true)
            ?: throw IOException("Drive: could not resolve folder for $path")
        val nonce = newNonce()
        val metadata = JsonObject().apply {
            addProperty("name", name)
            add("parents", gson.toJsonTree(listOf(dirId)))
            add("appProperties", JsonObject().apply { addProperty(NONCE_PROPERTY, nonce) })
        }
        val created = multipartUpload(
            "$uploadRoot/files?uploadType=multipart&fields=id,version,createdTime",
            "POST",
            metadata,
            bytes,
            "cas create",
        )
        sleeper(settleMs)
        val oldest = listByName(dirId, name).firstOrNull()
        val normPath = parts.joinToString("/")
        if (oldest == null || oldest.id == created.id) {
            fileIds[normPath] = created.id
            return CasResult.Ok(nonce)
        }
        // Another writer's file is older: undo ours and report the winner's token.
        deleteFile(created.id)
        fileIds[normPath] = oldest.id
        return CasResult.Conflict(casToken(oldest))
    }

    private fun updateIfMatch(path: String, existing: DriveFile, bytes: ByteArray): CasResult {
        val nonce = newNonce()
        val metadata = JsonObject().apply {
            add("appProperties", JsonObject().apply { addProperty(NONCE_PROPERTY, nonce) })
        }
        multipartUpload(
            "$uploadRoot/files/${existing.id}?uploadType=multipart&fields=id,version",
            "PATCH",
            metadata,
            bytes,
            "cas update",
        )
        sleeper(settleMs)
        val response = sendBytesWithRetry("cas verify") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/${existing.id}?fields=id,version,appProperties"))
                .header("Authorization", "Bearer $token")
                .timeout(REQUEST_TIMEOUT)
                .GET().build()
        }
        return when (response.statusCode()) {
            200 -> {
                val file = parseFile(parseJson(response, "cas verify"))
                    ?: throw IOException("Drive cas verify: bad file metadata")
                if (file.appProperties[NONCE_PROPERTY] == nonce) CasResult.Ok(nonce)
                else CasResult.Conflict(casToken(file))
            }
            404 -> {
                invalidateFile(path, existing.id)
                CasResult.Conflict(null)
            }
            else -> throw IOException(errorMessage("cas verify", response))
        }
    }

    override fun upload(path: String, file: Path, progress: (Long) -> Unit) {
        val parts = splitPath(path)
        val name = parts.last()
        val normPath = parts.joinToString("/")
        val total = Files.size(file)
        val existing = findFile(path)
        val dirId = if (existing == null) {
            folderId(parts.dropLast(1), create = true)
                ?: throw IOException("Drive: could not resolve folder for $path")
        } else {
            ""
        }
        val uploaded = if (total <= MULTIPART_MAX_BYTES) {
            val metadata = if (existing != null) {
                JsonObject().apply { addProperty("name", name) }
            } else {
                JsonObject().apply {
                    addProperty("name", name)
                    add("parents", gson.toJsonTree(listOf(dirId)))
                }
            }
            stampNonce(metadata)
            val bytes = Files.readAllBytes(file)
            val url = if (existing != null) {
                "$uploadRoot/files/${existing.id}?uploadType=multipart&fields=id,version"
            } else {
                "$uploadRoot/files?uploadType=multipart&fields=id,version"
            }
            val result = multipartUpload(url, if (existing != null) "PATCH" else "POST", metadata, bytes, "upload")
            progress(total)
            result
        } else {
            resumableUpload(existing, dirId, name, file, total, progress)
        }
        fileIds[normPath] = uploaded.id
        removeDuplicates(parts, name, uploaded.id)
    }

    /**
     * Drive allows several files with one name; an interrupted or repeated create (its name query is
     * eventually consistent) can leave extra copies, and then reads and size checks may each pick a
     * different one: "Pack upload incomplete" forever (B48). After an upload, keep only [keepId].
     */
    private fun removeDuplicates(parts: List<String>, name: String, keepId: String) {
        try {
            val dirId = folderId(parts.dropLast(1), create = false) ?: return
            for (entry in listByName(dirId, name)) {
                if (entry.id != keepId) deleteFile(entry.id)
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Drive: could not remove duplicate copies of {}: {}", name, e.javaClass.simpleName)
        }
    }

    private fun resumableUpload(
        existing: DriveFile?,
        dirId: String,
        name: String,
        file: Path,
        total: Long,
        progress: (Long) -> Unit,
    ): DriveFile {
        val metadata = if (existing != null) {
            JsonObject().apply { addProperty("name", name) }
        } else {
            JsonObject().apply {
                addProperty("name", name)
                add("parents", gson.toJsonTree(listOf(dirId)))
            }
        }
        stampNonce(metadata)
        val initUrl = if (existing != null) {
            "$uploadRoot/files/${existing.id}?uploadType=resumable&fields=id,version"
        } else {
            "$uploadRoot/files?uploadType=resumable&fields=id,version"
        }
        val initResponse = sendBytesWithRetry("resumable init") { token ->
            HttpRequest.newBuilder(URI.create(initUrl))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("X-Upload-Content-Type", "application/octet-stream")
                .header("X-Upload-Content-Length", total.toString())
                .timeout(REQUEST_TIMEOUT)
                .method(
                    if (existing != null) "PATCH" else "POST",
                    HttpRequest.BodyPublishers.ofString(gson.toJson(metadata), StandardCharsets.UTF_8),
                )
                .build()
        }
        if (initResponse.statusCode() !in 200..299) throw IOException(errorMessage("resumable init", initResponse))
        val location = initResponse.headers().firstValue("Location").orElse(null)
            ?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IOException("Drive resumable init: missing Location header")
        val sessionUrl = URI.create("$uploadRoot/").resolve(location).toString()

        var offset = 0L
        var result: DriveFile? = null
        while (offset < total) {
            val chunkLength = minOf(CHUNK_BYTES.toLong(), total - offset).toInt()
            val chunk = readChunk(file, offset, chunkLength)
            val end = offset + chunk.size - 1L
            val contentRange = "bytes $offset-$end/$total"
            val response = sendBytesWithRetry("resumable chunk") { token ->
                HttpRequest.newBuilder(URI.create(sessionUrl))
                    .header("Authorization", "Bearer $token")
                    .header("Content-Range", contentRange)
                    .timeout(REQUEST_TIMEOUT)
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(chunk))
                    .build()
            }
            val status = response.statusCode()
            offset += chunk.size
            when {
                status == 308 -> progress(offset)
                status in 200..299 -> {
                    val parsed = parseFile(parseJson(response, "resumable chunk"))
                    val id = parsed?.id?.takeIf { it.isNotEmpty() }
                        ?: existing?.id
                        ?: throw IOException("Drive resumable upload: missing id")
                    result = DriveFile(id = id, version = parsed?.version ?: "")
                    progress(offset)
                }
                else -> throw IOException(errorMessage("resumable chunk", response))
            }
            if (result != null) break
        }
        return result ?: throw IOException("Drive resumable upload: incomplete ($offset of $total bytes)")
    }

    override fun readRange(path: String, offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val start = offset.coerceAtLeast(0L)
        val file = findFile(path) ?: throw IOException("Drive file not found: $path")
        val response = sendBytesWithRetry("readRange") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/${file.id}?alt=media"))
                .header("Authorization", "Bearer $token")
                .header("Range", "bytes=$start-${start + length - 1L}")
                .timeout(REQUEST_TIMEOUT)
                .GET().build()
        }
        return when (response.statusCode()) {
            206 -> {
                val body = response.body()
                if (body.size > length) body.copyOf(length) else body
            }
            200 -> {
                val all = response.body()
                if (start >= all.size) {
                    ByteArray(0)
                } else {
                    all.copyOfRange(start.toInt(), minOf(all.size.toLong(), start + length.toLong()).toInt())
                }
            }
            416 -> ByteArray(0)
            404 -> {
                invalidateFile(path, file.id)
                throw IOException("Drive file not found: $path")
            }
            else -> throw IOException(errorMessage("readRange", response))
        }
    }

    override fun download(path: String, target: Path) {
        download(path, target, onBytes = {})
    }

    override fun download(path: String, target: Path, onBytes: (Long) -> Unit) {
        val file = findFile(path) ?: throw IOException("Drive file not found: $path")
        val absoluteTarget = target.toAbsolutePath()
        val parent = absoluteTarget.parent
        if (parent != null) Files.createDirectories(parent)
        val response = sendWithRetry(
            what = "download",
            bodyHandler = HttpResponse.BodyHandlers.ofInputStream(),
            closeBody = { stream -> runCatching { stream.close() } },
        ) { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/${file.id}?alt=media"))
                .header("Authorization", "Bearer $token")
                .timeout(REQUEST_TIMEOUT)
                .GET().build()
        }
        if (response.statusCode() != 200) {
            val status = response.statusCode()
            val body = response.body().use { stream -> stream.readUpTo(512) }
            if (status == 404) {
                invalidateFile(path, file.id)
                throw IOException("Drive file not found: $path")
            }
            throw IOException(errorMessage("download", status, body))
        }
        val temp = if (parent != null) {
            Files.createTempFile(parent, absoluteTarget.fileName.toString() + ".", ".part")
        } else {
            Files.createTempFile(absoluteTarget.fileName.toString() + ".", ".part")
        }
        try {
            response.body().use { stream ->
                copyReporting(stream, temp, onBytes)
            }
            try {
                Files.move(temp, absoluteTarget, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, absoluteTarget, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Throwable) {
            runCatching { Files.deleteIfExists(temp) }
            throw e
        }
    }

    override fun list(prefix: String): List<RemoteFile> {
        val baseParts = prefix.split('/').filter { it.isNotEmpty() }
        val dirId = folderId(baseParts, create = false) ?: return emptyList()
        val out = ArrayList<RemoteFile>()
        collectChildren(dirId, baseParts, out)
        out.sortBy { it.path }
        return out
    }

    private fun collectChildren(dirId: String, baseParts: List<String>, out: MutableList<RemoteFile>) {
        val query = "'${escapeQuery(dirId)}' in parents and trashed=false"
        val children = listFiles(query, "files(id,name,size,version,mimeType)", what = "list")
        for (element in children) {
            val entry = parseFile(element) ?: continue
            if (entry.name.isEmpty()) continue
            val childParts = baseParts + entry.name
            if (entry.mimeType == FOLDER_MIME) {
                collectChildren(entry.id, childParts, out)
            } else {
                out.add(RemoteFile(childParts.joinToString("/"), entry.size, entry.version))
            }
        }
    }

    override fun delete(path: String) {
        val parts = splitPath(path)
        val name = parts.last()
        fileIds.remove(parts.joinToString("/"))
        val dirId = folderId(parts.dropLast(1), create = false) ?: return
        for (entry in listByName(dirId, name)) {
            deleteFile(entry.id)
        }
    }

    override fun quota(): Quota {
        val response = sendBytesWithRetry("quota") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/about?fields=storageQuota"))
                .header("Authorization", "Bearer $token")
                .timeout(REQUEST_TIMEOUT)
                .GET().build()
        }
        if (response.statusCode() != 200) throw IOException(errorMessage("quota", response))
        val storage = parseJson(response, "quota").obj("storageQuota")
            ?: throw IOException("Drive quota: missing storageQuota")
        val limit = storage.strLenient("limit")?.toLongOrNull() ?: Long.MAX_VALUE
        val usage = storage.strLenient("usage")?.toLongOrNull() ?: 0L
        return Quota(totalBytes = limit, usedBytes = usage)
    }

    override fun serverTimeMillis(): Long {
        val skew = skewMillis
        return if (hasClockSample) System.currentTimeMillis() + skew else System.currentTimeMillis()
    }

    // ---------------------------------------------------------------- HTTP plumbing

    /**
     * Sends one logical request: retries 429/5xx and transport errors with the 0.5/1/2/4 s backoff
     * schedule, and on 401 refreshes the token once (`forceRefresh = true`) and retries. A
     * [DriveAuthException] from [tokens] is never caught here: it propagates to the caller.
     */
    private fun sendBytesWithRetry(what: String, build: (token: String) -> HttpRequest): HttpResponse<ByteArray> =
        sendWithRetry(what, HttpResponse.BodyHandlers.ofByteArray(), {}, build)

    private fun <T> sendWithRetry(
        what: String,
        bodyHandler: HttpResponse.BodyHandler<T>,
        closeBody: (T) -> Unit = {},
        build: (token: String) -> HttpRequest,
    ): HttpResponse<T> {
        var token: String? = null
        var refreshedOn401 = false
        var failures = 0
        while (true) {
            val currentToken = token ?: tokens.accessToken().also { token = it }
            val response: HttpResponse<T> = try {
                http.send(build(currentToken), bodyHandler)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Drive $what interrupted", e)
            } catch (e: IOException) {
                if (failures >= BACKOFF_MILLIS.size) {
                    throw IOException("Drive $what failed with an I/O error after ${failures + 1} attempts", e)
                }
                PermaLan.LOG.warn("Drive {}: I/O error ({})", what, e.javaClass.simpleName)
                sleeper(BACKOFF_MILLIS[failures])
                failures++
                continue
            }
            recordServerDate(response)
            val status = response.statusCode()
            if (status == 401 && !refreshedOn401) {
                refreshedOn401 = true
                closeBody(response.body())
                token = tokens.accessToken(forceRefresh = true)
                continue
            }
            if (status == 429 || status in 500..599) {
                if (failures >= BACKOFF_MILLIS.size) return response
                closeBody(response.body())
                PermaLan.LOG.warn("Drive {}: HTTP {} (retrying {}/{})", what, status, failures + 1, BACKOFF_MILLIS.size)
                sleeper(BACKOFF_MILLIS[failures])
                failures++
                continue
            }
            return response
        }
    }

    private fun recordServerDate(response: HttpResponse<*>) {
        val date = response.headers().firstValue("Date").orElse(null) ?: return
        val serverMillis = try {
            OffsetDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        } catch (_: Exception) {
            try {
                ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            } catch (_: Exception) {
                return
            }
        }
        skewMillis = serverMillis - System.currentTimeMillis()
        hasClockSample = true
    }

    /**
     * Lists every entry matching [query], following `nextPageToken`. [fields] is sent as
     * `nextPageToken,<fields>` so Drive returns the pagination token.
     */
    private fun listFiles(query: String, fields: String, orderBy: String? = null, what: String): List<JsonObject> {
        val requestedFields = if (fields.contains("nextPageToken")) fields else "nextPageToken,$fields"
        val out = ArrayList<JsonObject>()
        var pageToken: String? = null
        do {
            val url = StringBuilder("$apiRoot/files?q=").append(encode(query))
                .append("&fields=").append(encode(requestedFields))
                .apply { if (orderBy != null) append("&orderBy=").append(encode(orderBy)) }
                .append("&pageSize=1000")
                .apply { if (pageToken != null) append("&pageToken=").append(encode(pageToken!!)) }
                .toString()
            val response = sendBytesWithRetry(what) { token ->
                HttpRequest.newBuilder(URI.create(url))
                    .header("Authorization", "Bearer $token")
                    .timeout(REQUEST_TIMEOUT)
                    .GET().build()
            }
            if (response.statusCode() != 200) throw IOException(errorMessage(what, response))
            val json = parseJson(response, what)
            json.arr("files")?.forEach { element -> if (element.isJsonObject) out.add(element.asJsonObject) }
            pageToken = json.str("nextPageToken")?.takeIf { it.isNotEmpty() }
        } while (pageToken != null)
        return out
    }

    private fun parseJson(response: HttpResponse<ByteArray>, what: String): JsonObject {
        val text = String(response.body(), StandardCharsets.UTF_8)
        return try {
            val element = parseJson(text)
            if (element.isJsonObject) element.asJsonObject
            else throw IOException("Drive $what: response is not a JSON object")
        } catch (e: JsonParseException) {
            throw IOException("Drive $what: invalid JSON", e)
        }
    }

    private fun parseFile(json: JsonObject): DriveFile? {
        val id = json.str("id") ?: return null
        val props = json.obj("appProperties")?.let { obj ->
            val out = HashMap<String, String>()
            for ((key, value) in obj.entrySet()) {
                if (value != null && value.isJsonPrimitive) out[key] = value.asString
            }
            out
        } ?: emptyMap()
        return DriveFile(
            id = id,
            name = json.str("name") ?: "",
            size = json.str("size")?.toLongOrNull() ?: 0L,
            version = json.str("version") ?: "",
            createdTime = json.str("createdTime") ?: "",
            appProperties = props,
            mimeType = json.str("mimeType") ?: "",
            trashed = json.bool("trashed") ?: false,
        )
    }

    private fun multipartUpload(
        url: String,
        method: String,
        metadata: JsonObject,
        bytes: ByteArray,
        what: String,
    ): DriveFile {
        val boundary = "permalan_" + newNonce() + newNonce()
        val payload = buildMultipart(metadata, bytes, boundary)
        val response = sendBytesWithRetry(what) { token ->
            HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "multipart/related; boundary=$boundary")
                .timeout(REQUEST_TIMEOUT)
                .method(method, HttpRequest.BodyPublishers.ofByteArray(payload))
                .build()
        }
        if (response.statusCode() !in 200..299) throw IOException(errorMessage(what, response))
        val file = parseFile(parseJson(response, what)) ?: throw IOException("Drive $what: bad file metadata")
        if (file.id.isEmpty()) throw IOException("Drive $what: missing id")
        return file
    }

    private fun buildMultipart(metadata: JsonObject, bytes: ByteArray, boundary: String): ByteArray {
        val head = ("--$boundary\r\n" +
            "Content-Type: application/json; charset=UTF-8\r\n\r\n" +
            gson.toJson(metadata) + "\r\n" +
            "--$boundary\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n").toByteArray(StandardCharsets.UTF_8)
        val tail = "\r\n--$boundary--".toByteArray(StandardCharsets.UTF_8)
        val out = ByteArray(head.size + bytes.size + tail.size)
        System.arraycopy(head, 0, out, 0, head.size)
        System.arraycopy(bytes, 0, out, head.size, bytes.size)
        System.arraycopy(tail, 0, out, head.size + bytes.size, tail.size)
        return out
    }

    private fun readChunk(file: Path, offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        RandomAccessFile(file.toFile(), "r").use { raf ->
            raf.seek(offset)
            val buffer = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = raf.read(buffer, read, length - read)
                if (n < 0) break
                read += n
            }
            return if (read == length) buffer else buffer.copyOf(read)
        }
    }

    private fun errorMessage(what: String, response: HttpResponse<ByteArray>): String =
        errorMessage(what, response.statusCode(), response.body())

    private fun errorMessage(what: String, status: Int, body: ByteArray): String {
        val snippet = String(body, StandardCharsets.UTF_8).trim().take(300)
        return "Drive $what failed: HTTP $status${if (snippet.isNotEmpty()) " $snippet" else ""}"
    }

    private fun splitPath(path: String): List<String> {
        val parts = path.trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) throw IllegalArgumentException("Drive path is empty: '$path'")
        return parts
    }

    private fun escapeQuery(value: String): String =
        value.replace("\\", "\\\\").replace("'", "\\'")

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    /** A random [byteCount]-byte value as lowercase hex. */
    private fun randomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        val sb = StringBuilder(byteCount * 2)
        for (b in bytes) sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xff))
        return sb.toString()
    }

    /** Per-call nonce written to `appProperties.plw` (16 hex chars). */
    private fun newNonce(): String = randomHex(8)

    companion object {
        const val ROOT_NAME = "PermaLAN"
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val NONCE_PROPERTY = "plw"
        private const val MULTIPART_MAX_BYTES: Long = 5L shl 20
        private const val CHUNK_BYTES: Int = 8 shl 20
        private val BACKOFF_MILLIS = longArrayOf(500L, 1_000L, 2_000L, 4_000L)
        private val REQUEST_TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}
