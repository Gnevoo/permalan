// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gboxes

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import dev.hopline.util.arr
import dev.hopline.util.obj
import dev.hopline.util.str
import dev.permalan.PermaLan
import dev.permalan.cloud.Quota
import dev.permalan.cloud.gdrive.DriveTokenSource
import dev.permalan.util.parseJson
import dev.permalan.util.readUpTo
import dev.permalan.util.strLenient
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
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

/**
 * [BoxFiles] over the Google Drive v3 REST API: id-level access to a fixed set of Drive files
 * ("boxes"), with no path lookup and no new files per virtual path.
 *
 * It reuses [dev.permalan.cloud.gdrive.DriveBackend]'s plumbing: access tokens come from [tokens]
 * (a 401 forces one refresh and retries the request); 429 and 5xx responses and transport errors
 * are retried with 0.5/1/2/4 s backoff through [sleeper]; the HTTP `Date` header feeds
 * [serverTimeMillis]. Writes: a PATCH media upload up to [MULTIPART_MAX_BYTES], a PATCH resumable
 * upload in [CHUNK_BYTES] chunks above it.
 *
 * Drive v3 has no conditional writes, so [casById] implements compare-and-set itself: it reads the
 * file's `version` and writes only when it matches [expectedVersion], tagging the multipart PATCH
 * with a random per-call nonce in `appProperties.plw`, waiting [settleMs], and re-reading: the
 * write succeeded only if the stored nonce is still ours.
 *
 * Tokens are never logged, and a [dev.permalan.cloud.gdrive.DriveAuthException] from [tokens]
 * propagates unchanged so callers can classify broker failures.
 */
class DriveFiles(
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
) : BoxFiles {

    private val apiRoot: String = apiBase.trimEnd('/')
    private val uploadRoot: String = uploadBase.trimEnd('/')
    private val gson: Gson = Gson()
    private val random = SecureRandom()

    @Volatile private var skewMillis: Long = 0L
    @Volatile private var hasClockSample: Boolean = false

    private data class DriveFile(
        val id: String,
        val version: String = "",
        val size: Long = 0L,
        val appProperties: Map<String, String> = emptyMap(),
    )

    // ---------------------------------------------------------------- metadata / read

    override fun meta(id: String): BoxMeta? {
        val response = sendBytesWithRetry("metadata") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/$id?fields=id,version,size,appProperties"))
                .header("Authorization", "Bearer $token")
                .timeout(REQUEST_TIMEOUT)
                .GET().build()
        }
        return when (response.statusCode()) {
            200 -> parseBoxMeta(parseJson(response, "metadata"))
            404 -> null
            else -> throw IOException(errorMessage("metadata", response))
        }
    }

    private fun parseBoxMeta(json: JsonObject): BoxMeta {
        val id = json.str("id") ?: throw IOException("Drive metadata: missing id")
        return BoxMeta(
            id = id,
            version = json.str("version") ?: "",
            size = json.str("size")?.toLongOrNull() ?: 0L,
            nonce = json.obj("appProperties")?.str(NONCE_PROPERTY),
        )
    }

    override fun read(id: String): Pair<ByteArray, String>? {
        val meta = meta(id) ?: return null
        val response = sendBytesWithRetry("read") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/$id?alt=media"))
                .header("Authorization", "Bearer $token")
                .timeout(REQUEST_TIMEOUT)
                .GET().build()
        }
        return when (response.statusCode()) {
            200 -> Pair(response.body(), meta.token)
            404 -> null
            else -> throw IOException(errorMessage("read", response))
        }
    }

    override fun readRange(id: String, offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val start = offset.coerceAtLeast(0L)
        val response = sendBytesWithRetry("readRange") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/$id?alt=media"))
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
            404 -> throw IOException("Drive file not found: $id")
            else -> throw IOException(errorMessage("readRange", response))
        }
    }

    override fun download(id: String, target: Path) {
        val absoluteTarget = target.toAbsolutePath()
        val parent = absoluteTarget.parent
        if (parent != null) Files.createDirectories(parent)
        val response = sendWithRetry(
            what = "download",
            bodyHandler = HttpResponse.BodyHandlers.ofInputStream(),
            closeBody = { stream -> runCatching { stream.close() } },
        ) { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/$id?alt=media"))
                .header("Authorization", "Bearer $token")
                .timeout(REQUEST_TIMEOUT)
                .GET().build()
        }
        if (response.statusCode() != 200) {
            val status = response.statusCode()
            val body = response.body().use { stream -> stream.readUpTo(512) }
            if (status == 404) throw IOException("Drive file not found: $id")
            throw IOException(errorMessage("download", status, body))
        }
        val temp = if (parent != null) {
            Files.createTempFile(parent, absoluteTarget.fileName.toString() + ".", ".part")
        } else {
            Files.createTempFile(absoluteTarget.fileName.toString() + ".", ".part")
        }
        try {
            response.body().use { stream ->
                Files.copy(stream, temp, StandardCopyOption.REPLACE_EXISTING)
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

    // ---------------------------------------------------------------- overwrite (unconditional)

    override fun overwrite(id: String, bytes: ByteArray): String {
        if (bytes.size.toLong() <= MULTIPART_MAX_BYTES) {
            val response = sendBytesWithRetry("overwrite") { token ->
                HttpRequest.newBuilder(URI.create("$uploadRoot/files/$id?uploadType=media&fields=id,version"))
                    .header("Authorization", "Bearer $token")
                    .header("Content-Type", "application/octet-stream")
                    .timeout(REQUEST_TIMEOUT)
                    .method("PATCH", HttpRequest.BodyPublishers.ofByteArray(bytes))
                    .build()
            }
            if (response.statusCode() !in 200..299) throw IOException(errorMessage("overwrite", response))
            return stamp(id)
        }
        resumableUpload(
            id = id,
            total = bytes.size.toLong(),
            readChunk = { offset, length ->
                val from = offset.toInt()
                bytes.copyOfRange(from, minOf(from + length, bytes.size))
            },
            progress = {},
        )
        return stamp(id)
    }

    override fun overwriteFile(id: String, file: Path, progress: (Long) -> Unit): String {
        val total = Files.size(file)
        if (total <= MULTIPART_MAX_BYTES) {
            val bytes = Files.readAllBytes(file)
            val response = sendBytesWithRetry("overwrite") { token ->
                HttpRequest.newBuilder(URI.create("$uploadRoot/files/$id?uploadType=media&fields=id,version"))
                    .header("Authorization", "Bearer $token")
                    .header("Content-Type", "application/octet-stream")
                    .timeout(REQUEST_TIMEOUT)
                    .method("PATCH", HttpRequest.BodyPublishers.ofByteArray(bytes))
                    .build()
            }
            if (response.statusCode() !in 200..299) throw IOException(errorMessage("overwrite", response))
            progress(total)
            return stamp(id)
        }
        resumableUpload(
            id = id,
            total = total,
            readChunk = { offset, length -> readChunk(file, offset, length) },
            progress = progress,
        )
        return stamp(id)
    }

    /**
     * PATCH resumable upload over the existing file [id] (metadata untouched; an empty JSON object
     * in a PATCH leaves Drive's metadata as it is). Sends [total] bytes from [readChunk] in
     * [CHUNK_BYTES] chunks and reports cumulative bytes sent to [progress]. Returns the new version.
     */
    private fun resumableUpload(
        id: String,
        total: Long,
        readChunk: (offset: Long, length: Int) -> ByteArray,
        progress: (Long) -> Unit,
    ): String {
        val initResponse = sendBytesWithRetry("resumable init") { token ->
            HttpRequest.newBuilder(URI.create("$uploadRoot/files/$id?uploadType=resumable&fields=id,version"))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("X-Upload-Content-Type", "application/octet-stream")
                .header("X-Upload-Content-Length", total.toString())
                .timeout(REQUEST_TIMEOUT)
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                .build()
        }
        if (initResponse.statusCode() !in 200..299) throw IOException(errorMessage("resumable init", initResponse))
        val location = initResponse.headers().firstValue("Location").orElse(null)
            ?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IOException("Drive resumable init: missing Location header")
        val sessionUrl = URI.create("$uploadRoot/").resolve(location).toString()

        var offset = 0L
        var version: String? = null
        while (offset < total) {
            val chunkLength = minOf(CHUNK_BYTES.toLong(), total - offset).toInt()
            val chunk = readChunk(offset, chunkLength)
            if (chunk.isEmpty()) throw IOException("Drive resumable upload: short read at $offset of $total bytes")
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
                    val parsed = parseJson(response, "resumable chunk")
                    version = parsed.str("version") ?: ""
                    progress(offset)
                }
                else -> throw IOException(errorMessage("resumable chunk", response))
            }
            if (version != null) break
        }
        val result = version ?: throw IOException("Drive resumable upload: incomplete ($offset of $total bytes)")
        return result.ifEmpty { requireVersion(id) }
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

    /** Tags the current content with a fresh nonce (metadata-only PATCH) and returns it as the CAS token. */
    private fun stamp(id: String): String {
        val nonce = newNonce()
        val body = JsonObject().apply { add("appProperties", JsonObject().apply { addProperty(NONCE_PROPERTY, nonce) }) }
        val response = sendBytesWithRetry("stamp") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/$id?fields=id"))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json; charset=UTF-8")
                .timeout(REQUEST_TIMEOUT)
                .method("PATCH", HttpRequest.BodyPublishers.ofString(gson.toJson(body), StandardCharsets.UTF_8))
                .build()
        }
        if (response.statusCode() !in 200..299) throw IOException(errorMessage("stamp", response))
        return nonce
    }

    private fun requireVersion(id: String): String {
        val meta = meta(id) ?: throw IOException("Drive: file $id vanished after write")
        return meta.version
    }

    // ---------------------------------------------------------------- compare-and-set

    override fun casById(id: String, bytes: ByteArray, expectedVersion: String): BoxCas {
        val current = meta(id) ?: return BoxCas.Conflict(null)
        if (current.token != expectedVersion) return BoxCas.Conflict(current.token)
        val nonce = newNonce()
        val metadata = JsonObject().apply {
            add("appProperties", JsonObject().apply { addProperty(NONCE_PROPERTY, nonce) })
        }
        multipartUpload(
            "$uploadRoot/files/$id?uploadType=multipart&fields=id,version",
            "PATCH",
            metadata,
            bytes,
            "cas update",
        )
        sleeper(settleMs)
        val after = meta(id) ?: return BoxCas.Conflict(null)
        return if (after.nonce == nonce) BoxCas.Ok(nonce) else BoxCas.Conflict(after.token)
    }

    // ---------------------------------------------------------------- create / share

    override fun createFolder(name: String): String {
        val metadata = JsonObject().apply {
            addProperty("name", name)
            addProperty("mimeType", FOLDER_MIME)
            add("parents", gson.toJsonTree(listOf("root")))
        }
        val response = sendBytesWithRetry("folder create") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files?fields=id"))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json; charset=UTF-8")
                .timeout(REQUEST_TIMEOUT)
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(metadata), StandardCharsets.UTF_8))
                .build()
        }
        if (response.statusCode() !in 200..299) throw IOException(errorMessage("folder create", response))
        return parseJson(response, "folder create").str("id")?.takeIf { it.isNotEmpty() }
            ?: throw IOException("Drive folder create: missing id")
    }

    override fun createFile(parentId: String, name: String, bytes: ByteArray): String {
        val metadata = JsonObject().apply {
            addProperty("name", name)
            add("parents", gson.toJsonTree(listOf(parentId)))
        }
        val created = multipartUpload(
            "$uploadRoot/files?uploadType=multipart&fields=id,version",
            "POST",
            metadata,
            bytes,
            "create file",
        )
        return created.id
    }

    override fun setAnyoneReader(id: String) {
        val body = JsonObject().apply {
            addProperty("type", "anyone")
            addProperty("role", "reader")
        }
        val response = sendBytesWithRetry("share anyone") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/$id/permissions?fields=id"))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json; charset=UTF-8")
                .timeout(REQUEST_TIMEOUT)
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body), StandardCharsets.UTF_8))
                .build()
        }
        if (response.statusCode() !in 200..299) throw IOException(errorMessage("share anyone", response))
    }

    override fun share(fileId: String, email: String): String {
        val body = JsonObject().apply {
            addProperty("type", "user")
            addProperty("role", "writer")
            addProperty("emailAddress", email)
        }
        val response = sendBytesWithRetry("share") { token ->
            HttpRequest.newBuilder(
                URI.create("$apiRoot/files/$fileId/permissions?sendNotificationEmail=false&fields=id"),
            )
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json; charset=UTF-8")
                .timeout(REQUEST_TIMEOUT)
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body), StandardCharsets.UTF_8))
                .build()
        }
        if (response.statusCode() !in 200..299) throw IOException(errorMessage("share", response))
        return parseJson(response, "share").str("id")?.takeIf { it.isNotEmpty() }
            ?: throw IOException("Drive share: missing permission id")
    }

    override fun listPermissions(fileId: String): List<Pair<String, String>> {
        val response = sendBytesWithRetry("list permissions") { token ->
            HttpRequest.newBuilder(
                URI.create("$apiRoot/files/$fileId/permissions?fields=permissions(id,type,emailAddress)"),
            )
                .header("Authorization", "Bearer $token")
                .timeout(REQUEST_TIMEOUT)
                .GET().build()
        }
        if (response.statusCode() != 200) throw IOException(errorMessage("list permissions", response))
        val permissions = parseJson(response, "list permissions").arr("permissions") ?: return emptyList()
        val out = ArrayList<Pair<String, String>>()
        for (element in permissions) {
            if (!element.isJsonObject) continue
            val permission = element.asJsonObject
            if (permission.str("type") != "user") continue
            val id = permission.str("id")?.takeIf { it.isNotEmpty() } ?: continue
            val email = permission.str("emailAddress") ?: continue
            out.add(Pair(id, email))
        }
        return out
    }

    override fun removePermission(fileId: String, permissionId: String) {
        val response = sendBytesWithRetry("remove permission") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/$fileId/permissions/$permissionId"))
                .header("Authorization", "Bearer $token")
                .timeout(REQUEST_TIMEOUT)
                .DELETE().build()
        }
        if (response.statusCode() !in 200..299) throw IOException(errorMessage("remove permission", response))
    }

    // ---------------------------------------------------------------- quota / clock / trash

    override fun quota(): Quota {
        val response = sendBytesWithRetry("quota") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/about?fields=storageQuota(limit,usage)"))
                .header("Authorization", "Bearer $token")
                .timeout(REQUEST_TIMEOUT)
                .GET().build()
        }
        if (response.statusCode() != 200) throw IOException(errorMessage("quota", response))
        val storage = parseJson(response, "quota").obj("storageQuota")
            ?: throw IOException("Drive quota: missing storageQuota")
        val limit = storage.strLenient("limit")?.toLongOrNull() ?: (Long.MAX_VALUE / 2)
        val usage = storage.strLenient("usage")?.toLongOrNull() ?: 0L
        return Quota(totalBytes = limit, usedBytes = usage)
    }

    /**
     * The e-mail of the Google account behind [tokens] (`about?fields=user(emailAddress)`), or null
     * when the call fails: it is only used for player-facing messages, so any failure degrades to
     * "unknown e-mail" instead of interrupting the flow.
     */
    fun userEmail(): String? {
        val response = try {
            sendBytesWithRetry("user email") { token ->
                HttpRequest.newBuilder(URI.create("$apiRoot/about?fields=user(emailAddress)"))
                    .header("Authorization", "Bearer $token")
                    .timeout(REQUEST_TIMEOUT)
                    .GET().build()
            }
        } catch (_: Exception) {
            return null
        }
        if (response.statusCode() != 200) return null
        return try {
            parseJson(response, "user email").obj("user")?.str("emailAddress")
        } catch (_: Exception) {
            null
        }
    }

    override fun serverTimeMillis(): Long {
        val skew = skewMillis
        return if (hasClockSample) System.currentTimeMillis() + skew else System.currentTimeMillis()
    }

    override fun trash(id: String) {
        val response = sendBytesWithRetry("trash") { token ->
            HttpRequest.newBuilder(URI.create("$apiRoot/files/$id"))
                .header("Authorization", "Bearer $token")
                .timeout(REQUEST_TIMEOUT)
                .DELETE().build()
        }
        when (response.statusCode()) {
            404 -> return
            in 200..299 -> return
            else -> throw IOException(errorMessage("trash", response))
        }
    }

    // ---------------------------------------------------------------- HTTP plumbing

    /**
     * Sends one logical request: retries 429/5xx and transport errors with the 0.5/1/2/4 s backoff
     * schedule, and on 401 refreshes the token once (`forceRefresh = true`) and retries. A
     * [dev.permalan.cloud.gdrive.DriveAuthException] from [tokens] is never caught here: it
     * propagates to the caller.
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
            version = json.str("version") ?: "",
            size = json.str("size")?.toLongOrNull() ?: 0L,
            appProperties = props,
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

    private fun errorMessage(what: String, response: HttpResponse<ByteArray>): String =
        errorMessage(what, response.statusCode(), response.body())

    private fun errorMessage(what: String, status: Int, body: ByteArray): String {
        val snippet = String(body, StandardCharsets.UTF_8).trim().take(300)
        return "Drive $what failed: HTTP $status${if (snippet.isNotEmpty()) " $snippet" else ""}"
    }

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
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val NONCE_PROPERTY = "plw"
        private const val MULTIPART_MAX_BYTES: Long = 5L shl 20
        private const val CHUNK_BYTES: Int = 8 shl 20
        private val BACKOFF_MILLIS = longArrayOf(500L, 1_000L, 2_000L, 4_000L)
        private val REQUEST_TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}
