// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gscript

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.Quota
import dev.permalan.cloud.RemoteFile
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.Versioned
import dev.hopline.util.arr
import dev.permalan.util.bool
import dev.permalan.util.long
import dev.hopline.util.obj
import dev.hopline.util.str
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import dev.permalan.util.parseJson

/**
 * [StorageBackend] backed by a Google Apps Script web app bridge (`gdrive-bridge.gs`).
 *
 * Requests are sent as JSON `POST`s to [execUrl]; Apps Script responds with a `302` redirect to
 * a one-time result URL that must be fetched via `GET` (with automatic redirect following disabled
 * on [http] so `POST` is never replayed or dropped silently across hops).
 */
class GoogleScriptBackend(
    private val execUrl: String,
    private val http: HttpClient = HttpClient.newBuilder()
        // HTTP/1.1: with HTTP/2 every call shares one multiplexed connection, and when Google stalls
        // a stream all parallel calls (pings, prefetches, downloads) hang until the timeout.
        .version(HttpClient.Version.HTTP_1_1)
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(20))
        .build(),
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val driveApiBase: String = "https://www.googleapis.com/drive/v3/files",
    private val driveUploadBase: String = "https://www.googleapis.com/upload/drive/v3/files",
) : StorageBackend {

    override val id: String = "gscript"
    override val maxBlobBytes: Long = 8L shl 20
    override val uploadParallelism: Int = 6

    private val gson: Gson = GsonBuilder().serializeNulls().create()
    private val clockLock = Any()
    private var hasClockSample: Boolean = false
    private var skewMillis: Long = 0L
    private var lastPingLocalMillis: Long = 0L

    // ---------------------------------------------------------------- direct mode (Drive REST API)

    @Volatile private var directSupported: Boolean = true
    private var cachedToken: String? = null
    private var cachedTokenExpiresAtMillis: Long = 0L
    private val folderIds = ConcurrentHashMap<String, String>()
    private val fileIds = ConcurrentHashMap<String, String>()

    /** Pack path -> size, learnt from every packs listing. Packs are immutable, so a size never goes stale. */
    private val packSizes = ConcurrentHashMap<String, Long>()
    private val packListLock = Any()

    // Direct-upload registrations are batched: one bridge `register` call for all pending entries.
    private val pendingRegistrations = LinkedHashMap<String, String>()
    private val pendingRegistrationsLock = Any()

    private fun queueRegistration(path: String, id: String) {
        synchronized(pendingRegistrationsLock) {
            pendingRegistrations[path] = id
        }
    }

    /**
     * Sends every pending direct-upload registration in a single bridge `register` call. On failure
     * the entries stay pending and the exception is rethrown.
     */
    private fun flushRegistrations() {
        synchronized(pendingRegistrationsLock) {
            if (pendingRegistrations.isEmpty()) return
            val entries = pendingRegistrations.map { (path, id) -> mapOf("path" to path, "id" to id) }
            call("register", mapOf("entries" to entries))
            pendingRegistrations.clear()
        }
    }

    private class DriveUnauthorizedException(message: String) : IOException(message)

    private class DriveResponse(val status: Int, val body: ByteArray)

    /**
     * OAuth access token for the Drive REST API, cached until 5 minutes before expiry. Old bridge
     * deployments answer `op desconocida: token`; in that case direct mode is permanently disabled
     * (and `null` returned) so every call falls back to the classic bridge ops.
     */
    @Synchronized
    private fun accessToken(forceRefresh: Boolean = false): String? {
        if (!directSupported) return null
        val now = System.currentTimeMillis()
        val token = cachedToken
        if (!forceRefresh && token != null && cachedTokenExpiresAtMillis - now >= TOKEN_REFRESH_MARGIN_MILLIS) {
            return token
        }
        return try {
            val res = call("token", emptyMap())
            val fresh = res.str("token")
                ?: throw IOException("Google bridge token: missing token")
            val expiresAt = res.long("expiresAt")
                ?: throw IOException("Google bridge token: missing expiresAt")
            cachedToken = fresh
            cachedTokenExpiresAtMillis = expiresAt
            fresh
        } catch (e: NonRetryableBridgeException) {
            if (e.message?.contains("op desconocida") == true) {
                directSupported = false
                null
            } else {
                throw e
            }
        }
    }

    /** Drive folder id for a relative directory, created by the bridge on first use and cached. */
    private fun folderId(dir: String): String {
        folderIds[dir]?.let { return it }
        val res = call("folder", mapOf("dir" to dir))
        val id = res.str("id")
            ?: throw IOException("Google bridge folder: missing id")
        folderIds[dir] = id
        return id
    }

    /** Known Drive file id for [path], discovered through the bridge `locate` op if not cached. */
    private fun driveFileId(path: String): String {
        fileIds[path]?.let { return it }
        val res = call("locate", mapOf("paths" to listOf(path)))
        val id = res.obj("ids")?.str(path)
            ?: throw FileNotFoundException(path)
        fileIds[path] = id
        return id
    }

    private fun sendBytes(request: HttpRequest): HttpResponse<ByteArray> = try {
        http.send(request, HttpResponse.BodyHandlers.ofByteArray())
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw NonRetryableBridgeException("Drive request interrupted", e)
    }

    /**
     * GET `{driveApiBase}/{id}?alt=media`, optionally ranged, retrying on 5xx/429/IOException and
     * refreshing the token once on 401. Returns the first 200/206 response.
     */
    private fun driveMedia(id: String, range: String?): DriveResponse {
        var token = accessToken() ?: throw IOException("Drive request: no access token")
        var refreshed = false
        var lastError: IOException? = null
        for (attempt in 0 until MAX_ATTEMPTS) {
            try {
                val builder = HttpRequest.newBuilder(URI.create("$driveApiBase/$id?alt=media"))
                    .header("Authorization", "Bearer $token")
                    .timeout(REQUEST_TIMEOUT)
                    .GET()
                if (range != null) builder.header("Range", range)
                val response = sendBytes(builder.build())
                val status = response.statusCode()
                return when {
                    status == 200 || status == 206 -> DriveResponse(status, response.body())
                    status == 401 -> throw DriveUnauthorizedException("Drive HTTP $status")
                    status == 429 || status in 500..599 -> throw IOException("Drive HTTP $status")
                    else -> throw NonRetryableBridgeException("Drive HTTP $status")
                }
            } catch (e: DriveUnauthorizedException) {
                if (refreshed) throw e
                refreshed = true
                token = accessToken(forceRefresh = true) ?: throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt < MAX_ATTEMPTS - 1) sleeper(RETRY_BACKOFFS_MILLIS[attempt])
            }
        }
        throw lastError ?: IOException("Drive request failed")
    }

    /**
     * Drive multipart upload (`uploadType=multipart`): a metadata part (name + parent folder)
     * followed by the raw bytes in a single `multipart/related` body. Returns the created file id.
     */
    private fun driveMultipartUpload(token: String, name: String, dir: String, bytes: ByteArray): String {
        val metadata = JsonObject().apply {
            addProperty("name", name)
            if (dir.isNotEmpty()) {
                add("parents", gson.toJsonTree(listOf(folderId(dir))))
            }
        }
        val boundary = "permalan_" + java.lang.Long.toHexString(System.nanoTime())
        val payload = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" +
            gson.toJson(metadata) + "\r\n").toByteArray(StandardCharsets.UTF_8) +
            "--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray(StandardCharsets.UTF_8) +
            bytes +
            "\r\n--$boundary--".toByteArray(StandardCharsets.UTF_8)

        val request = HttpRequest.newBuilder(URI.create("$driveUploadBase?uploadType=multipart&fields=id"))
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "multipart/related; boundary=$boundary")
            .timeout(REQUEST_TIMEOUT)
            .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
            .build()

        val response = send(request)
        checkUpload(response.statusCode())
        val json = try {
            parseJson(response.body())
        } catch (e: JsonParseException) {
            throw NonRetryableBridgeException("Drive upload returned non-JSON", e)
        }
        return json.takeIf { it.isJsonObject }?.asJsonObject?.str("id")
            ?: throw IOException("Drive upload: missing id")
    }

    // ---------------------------------------------------------------- HTTP / bridge RPC

    private class NonRetryableBridgeException(
        message: String,
        cause: Throwable? = null,
    ) : IOException(message, cause)

    private fun call(op: String, fields: Map<String, Any?>): JsonObject {
        val startedNanos = System.nanoTime()
        try {
            val payload = LinkedHashMap<String, Any?>(fields.size + 1)
            payload["op"] = op
            payload.putAll(fields)
            val jsonBody = gson.toJson(payload)

            // The Apps Script bridge sometimes stalls a single request for 25-60 s while a fresh
            // request answers in ~1.5 s. Idempotent ops get a short timeout and more retries;
            // cas is never retried (it may have been applied) and put carries up to 1 MiB.
            val quick = op in QUICK_OPS
            val maxAttempts = when {
                op == "cas" -> 1
                quick -> QUICK_MAX_ATTEMPTS
                else -> MAX_ATTEMPTS
            }
            val timeout = when {
                // A big write through the bridge (no direct mode) needs minutes, not a retry.
                op == "cas" -> if (jsonBody.length > SMALL_UPLOAD_MAX_BYTES) REQUEST_TIMEOUT else CAS_TIMEOUT
                quick -> QUICK_TIMEOUT
                else -> REQUEST_TIMEOUT
            }
            var lastError: IOException? = null
            for (attempt in 0 until maxAttempts) {
                try {
                    return executeOnce(jsonBody, timeout)
                } catch (e: NonRetryableBridgeException) {
                    throw e
                } catch (e: IOException) {
                    lastError = e
                    if (attempt < maxAttempts - 1) {
                        PermaLan.LOG.info("gscript {} attempt {} failed ({}), retrying", op, attempt + 1, e.javaClass.simpleName)
                        sleeper(RETRY_BACKOFFS_MILLIS[minOf(attempt, RETRY_BACKOFFS_MILLIS.size - 1)])
                    }
                }
            }
            throw lastError ?: IOException("Google bridge request failed")
        } finally {
            val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L
            PermaLan.LOG.debug("gscript {} took {} ms", op, elapsedMs)
        }
    }

    private fun executeOnce(jsonBody: String, timeout: Duration = REQUEST_TIMEOUT): JsonObject {
        var currentUri = URI.create(execUrl)
        val postRequest = HttpRequest.newBuilder(currentUri)
            .header("Content-Type", "application/json")
            .timeout(timeout)
            .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
            .build()

        var response = send(postRequest)
        var hops = 0
        while (response.statusCode() in REDIRECT_STATUS_CODES) {
            if (hops >= MAX_REDIRECT_HOPS) {
                throw NonRetryableBridgeException("Google bridge: too many redirects")
            }
            val location = response.headers().firstValue("Location").orElse(null)
                ?: throw NonRetryableBridgeException(
                    "Google bridge: redirect ${response.statusCode()} missing Location header",
                )
            currentUri = currentUri.resolve(location)
            hops++
            val getRequest = HttpRequest.newBuilder(currentUri)
                .timeout(timeout)
                .GET()
                .build()
            response = send(getRequest)
        }

        val status = response.statusCode()
        if (status == 429 || status in 500..599) {
            throw IOException("Google bridge HTTP $status")
        }

        val bodyText = response.body() ?: ""
        // The deployed project has no doPost: the PermaLAN script was not pasted/saved into Code.gs
        // (it still holds the default "myFunction"), or the deployment points at an old version.
        if (bodyText.contains("doPost") && !bodyText.trimStart().startsWith("{")) {
            throw NonRetryableBridgeException(SCRIPT_MISSING_MESSAGE)
        }
        val element = try {
            parseJson(bodyText)
        } catch (e: JsonParseException) {
            throw NonRetryableBridgeException(NON_JSON_MESSAGE, e)
        }
        if (!element.isJsonObject) {
            throw NonRetryableBridgeException(NON_JSON_MESSAGE)
        }

        val json = element.asJsonObject
        val ok = json.bool("ok") == true
        if (!ok) {
            val error = json.str("error") ?: "unknown error"
            if (error.contains("has not been used in project") || error.contains("accessNotConfigured") ||
                error.contains("SERVICE_DISABLED")
            ) {
                // The bridge's Cloud project lacks the Drive API (new Apps Script projects start without it).
                throw NonRetryableBridgeException(DRIVE_API_DISABLED_MESSAGE)
            }
            throw NonRetryableBridgeException("Google bridge: $error")
        }
        if (status !in 200..299) {
            throw NonRetryableBridgeException("Google bridge HTTP $status")
        }
        return json
    }

    private fun send(request: HttpRequest): HttpResponse<String> = try {
        http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw NonRetryableBridgeException("Google bridge request interrupted", e)
    }

    // ---------------------------------------------------------------- StorageBackend

    private fun isManifest(path: String): Boolean = path.substringBeforeLast('/', "").endsWith("/manifests")

    /**
     * A manifest straight from Drive: a big world's one is tens of MB, slow to move as base64 through
     * the bridge. Manifests are written once, so the etag is always the one of a first write.
     * Null when it cannot be read this way (old bridge, Drive error): the caller asks the bridge.
     */
    private fun readManifestDirect(path: String): Versioned? = try {
        if (accessToken() == null) null else Versioned(driveMedia(driveFileId(path), null).body, FIRST_ETAG)
    } catch (_: FileNotFoundException) {
        null
    } catch (e: IOException) {
        PermaLan.LOG.info("gscript direct manifest read failed ({}), asking the bridge", e.javaClass.simpleName)
        null
    }

    override fun readSmall(path: String): Versioned? {
        flushRegistrations()
        if (isManifest(path)) readManifestDirect(path)?.let { return it }
        val res = call("read", mapOf("path" to path))
        if (res.bool("absent") == true) return null
        val dataB64 = res.str("data")
            ?: throw IOException("Google bridge read: missing data")
        val etag = res.str("etag")
            ?: throw IOException("Google bridge read: missing etag")
        return Versioned(decodeBase64(dataB64), etag)
    }

    override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
        flushRegistrations()
        if (expectedEtag == null && bytes.size > SMALL_UPLOAD_MAX_BYTES) {
            createLargeDirect(path, bytes)?.let { return it }
        }
        return bridgeCas(path, bytes, expectedEtag)
    }

    /**
     * Creates a big file (the manifest of a big world) only if it does not exist yet. The bridge needs
     * minutes to store tens of MB: it did store them, but after our timeout, so every sync of a world
     * with a manifest over ~17 MB looked failed and its head was never committed. Here the bridge only
     * claims the name, atomically, with a tiny placeholder; the content then goes straight to Drive.
     * Null when the bridge has no direct mode.
     */
    private fun createLargeDirect(path: String, bytes: ByteArray): CasResult? {
        if (accessToken() == null) return null
        val claimed = bridgeCas(path, PLACEHOLDER, null)
        if (claimed !is CasResult.Ok) return claimed
        try {
            driveReplaceContent(driveFileId(path), bytes)
        } catch (e: IOException) {
            // Never leave a placeholder that looks like a real file.
            runCatching { delete(path) }
            // Drive refuses the direct upload (not a passing error): the slow way still works.
            if (e is NonRetryableBridgeException && !Thread.currentThread().isInterrupted) return null
            throw e
        }
        return claimed
    }

    /** Replaces the content of a Drive file with one resumable upload, retried on 5xx/429/IOException. */
    private fun driveReplaceContent(id: String, bytes: ByteArray) {
        var token = accessToken() ?: throw IOException("Drive request: no access token")
        var refreshed = false
        var lastError: IOException? = null
        for (attempt in 0 until MAX_ATTEMPTS) {
            try {
                val start = send(
                    HttpRequest.newBuilder(URI.create("$driveUploadBase/$id?uploadType=resumable&fields=id,size"))
                        .header("Authorization", "Bearer $token")
                        .header("Content-Type", "application/json; charset=UTF-8")
                        .header("X-Upload-Content-Type", "application/octet-stream")
                        .header("X-Upload-Content-Length", bytes.size.toString())
                        .timeout(REQUEST_TIMEOUT)
                        .method("PATCH", HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                )
                checkUpload(start.statusCode())
                val session = start.headers().firstValue("Location").orElse(null)
                    ?: throw IOException("Drive upload: missing session")
                val done = send(
                    HttpRequest.newBuilder(URI.create(session))
                        .header("Content-Type", "application/octet-stream")
                        .timeout(REQUEST_TIMEOUT)
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
                        .build(),
                )
                checkUpload(done.statusCode())
                val size = runCatching { parseJson(done.body()).asJsonObject.str("size")?.toLongOrNull() }.getOrNull()
                if (size != bytes.size.toLong()) throw IOException("Drive upload incomplete: $size of ${bytes.size} bytes")
                return
            } catch (e: DriveUnauthorizedException) {
                if (refreshed) throw e
                refreshed = true
                token = accessToken(forceRefresh = true) ?: throw e
            } catch (e: NonRetryableBridgeException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt < MAX_ATTEMPTS - 1) sleeper(RETRY_BACKOFFS_MILLIS[attempt])
            }
        }
        throw lastError ?: IOException("Drive upload failed")
    }

    private fun checkUpload(status: Int) {
        when {
            status in 200..299 -> {}
            status == 401 -> throw DriveUnauthorizedException("Drive upload HTTP $status")
            status == 429 || status in 500..599 -> throw IOException("Drive upload HTTP $status")
            else -> throw NonRetryableBridgeException("Drive upload HTTP $status")
        }
    }

    private fun bridgeCas(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
        val dataB64 = Base64.getEncoder().encodeToString(bytes)
        val res = call("cas", mapOf("path" to path, "data" to dataB64, "expected" to expectedEtag))
        if (res.bool("conflict") == true) {
            val current = res.str("current")
            return CasResult.Conflict(current)
        }
        val etag = res.str("etag")
            ?: throw IOException("Google bridge cas: missing etag")
        return CasResult.Ok(etag)
    }

    override fun upload(path: String, file: Path, progress: (Long) -> Unit) {
        val bytes = Files.readAllBytes(file)
        if (bytes.size.toLong() <= SMALL_UPLOAD_MAX_BYTES) {
            val dataB64 = Base64.getEncoder().encodeToString(bytes)
            call("put", mapOf("path" to path, "data" to dataB64))
            progress(bytes.size.toLong())
            return
        }
        val token = accessToken()
        if (token == null) {
            val dataB64 = Base64.getEncoder().encodeToString(bytes)
            call("put", mapOf("path" to path, "data" to dataB64))
            progress(bytes.size.toLong())
            return
        }

        val name = path.substringAfterLast('/')
        val dir = path.substringBeforeLast('/', "")
        var currentToken: String = token
        var refreshed = false
        var lastError: IOException? = null
        for (attempt in 0 until MAX_ATTEMPTS) {
            try {
                val id = driveMultipartUpload(currentToken, name, dir, bytes)
                queueRegistration(path, id)
                fileIds[path] = id
                progress(bytes.size.toLong())
                return
            } catch (e: DriveUnauthorizedException) {
                if (refreshed) throw e
                refreshed = true
                currentToken = accessToken(forceRefresh = true) ?: throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt < MAX_ATTEMPTS - 1) sleeper(RETRY_BACKOFFS_MILLIS[attempt])
            }
        }
        throw lastError ?: IOException("Drive upload failed")
    }

    override fun readRange(path: String, offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        if (accessToken() == null) {
            val res = call("get", mapOf("path" to path, "offset" to offset, "length" to length))
            return bridgeGetData(res)
        }
        val id = driveFileId(path)
        val resp = driveMedia(id, "bytes=$offset-${offset + length - 1L}")
        if (resp.status == 206) return resp.body
        val start = offset.toInt()
        if (start >= resp.body.size) {
            throw IOException("Drive: range past end of file (offset $offset, size ${resp.body.size})")
        }
        return resp.body.copyOfRange(start, minOf(resp.body.size, start + length))
    }

    /**
     * Each bridge call has seconds of latency and moves base64 text, so big files are fetched as
     * DOWNLOAD_SLICE-sized ranges over several concurrent calls instead of one whole-file get.
     */
    private fun downloadParallel(path: String, onBytes: (Long) -> Unit = {}): ByteArray {
        val parent = path.substringBeforeLast('/', "")
        val size = if (isPacksFolder(parent)) {
            packSize(path)
        } else {
            runCatching { list(parent).firstOrNull { it.path.trim('/') == path.trim('/') }?.size }.getOrNull()
        }
        if (size == null || size <= DOWNLOAD_SLICE) {
            val bytes = if (accessToken() != null) {
                val resp = driveMedia(driveFileId(path), null)
                if (resp.status != 200 && resp.status != 206) {
                    throw IOException("Drive HTTP ${resp.status}")
                }
                resp.body
            } else {
                val res = call("get", mapOf("path" to path))
                bridgeGetData(res)
            }
            onBytes(bytes.size.toLong())
            return bytes
        }
        val out = ByteArray(Math.toIntExact(size))
        val slices = (0 until size step DOWNLOAD_SLICE.toLong()).toList()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(DOWNLOAD_PARALLELISM, slices.size)) { r ->
            Thread(r, "PermaLAN-GDriveDownload").apply { isDaemon = true }
        }
        try {
            val futures = slices.map { offset ->
                pool.submit {
                    val len = minOf(DOWNLOAD_SLICE.toLong(), size - offset).toInt()
                    val part = readRange(path, offset, len)
                    if (part.size != len) throw IOException("Google bridge: short range at $offset (${part.size}/$len)")
                    System.arraycopy(part, 0, out, offset.toInt(), len)
                    onBytes(len.toLong())
                }
            }
            for (f in futures) {
                try {
                    f.get()
                } catch (e: java.util.concurrent.ExecutionException) {
                    futures.forEach { it.cancel(true) }
                    throw (e.cause as? IOException) ?: IOException("Google bridge download failed", e.cause)
                }
            }
        } finally {
            pool.shutdownNow()
        }
        return out
    }

    override fun download(path: String, target: Path) {
        download(path, target, onBytes = {})
    }

    override fun download(path: String, target: Path, onBytes: (Long) -> Unit) {
        val bytes = downloadParallel(path, onBytes)

        val absoluteTarget = target.toAbsolutePath()
        val parent = absoluteTarget.parent
        if (parent == null) {
            Files.write(absoluteTarget, bytes)
            return
        }
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, absoluteTarget.fileName.toString() + ".", ".part")
        try {
            Files.write(temp, bytes)
            try {
                Files.move(
                    temp,
                    absoluteTarget,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, absoluteTarget, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Throwable) {
            runCatching { Files.deleteIfExists(temp) }
            throw e
        }
    }

    private fun isPacksFolder(prefix: String): Boolean = prefix.trim('/').endsWith("/packs")

    /**
     * Size of one pack. The packs folder is listed at most once for a whole world download, however
     * many packs are fetched at the same time: listing it per pack made big worlds crawl, because the
     * bridge takes longer than its timeout to list a folder with hundreds of packs.
     */
    private fun packSize(path: String): Long? {
        val key = path.trim('/')
        packSizes[key]?.let { return it }
        synchronized(packListLock) {
            packSizes[key]?.let { return it }
            runCatching { list(key.substringBeforeLast('/')) }
            return packSizes[key]
        }
    }

    override fun list(prefix: String): List<RemoteFile> {
        if (!isPacksFolder(prefix)) return bridgeList(prefix)
        flushRegistrations()
        val files = try {
            accessToken()?.let { directList(prefix, it) }
        } catch (e: IOException) {
            PermaLan.LOG.info("gscript direct packs listing failed ({}), asking the bridge", e.javaClass.simpleName)
            null
        } ?: bridgeList(prefix)
        // Drive allows repeated names. Copies of different sizes: leave the size unknown, so the pack is
        // read whole from the registered copy instead of in slices cut to another copy's length.
        for ((path, copies) in files.groupBy { it.path.trim('/') }) {
            val sizes = copies.mapTo(HashSet()) { it.size }
            if (sizes.size == 1) packSizes[path] = sizes.first() else packSizes.remove(path)
        }
        return files
    }

    private fun bridgeList(prefix: String): List<RemoteFile> {
        flushRegistrations()
        val res = call("list", mapOf("prefix" to prefix))
        val array = res.arr("files") ?: return emptyList()
        val out = ArrayList<RemoteFile>(array.size())
        for (element in array) {
            if (!element.isJsonObject) continue
            val obj = element.asJsonObject
            val path = obj.str("path") ?: continue
            val size = obj.long("size") ?: 0L
            val etag = obj.str("etag") ?: ""
            out.add(RemoteFile(path, size, etag))
        }
        return out
    }

    /**
     * Direct-mode listing: GET the Drive `files.list` endpoint for the prefix folder. Any failure
     * (or a bridge without direct mode) falls back to the classic bridge `list` op.
     */
    override fun listQuick(prefix: String): List<RemoteFile> {
        val token = try {
            accessToken()
        } catch (e: IOException) {
            null
        } ?: return bridgeList(prefix)
        return try {
            directList(prefix, token)
        } catch (e: Exception) {
            PermaLan.LOG.debug("gscript listQuick failed ({}), falling back to bridge list", e.javaClass.simpleName)
            bridgeList(prefix)
        }
    }

    /** Every file directly inside [prefix], asked to the Drive API itself (all result pages). */
    private fun directList(prefix: String, token: String): List<RemoteFile> {
        val dir = prefix.trimEnd('/')
        val parentId = folderId(dir)
        val query = "'$parentId' in parents and trashed=false and mimeType!='application/vnd.google-apps.folder'"
        val encodedQuery = java.net.URLEncoder.encode(query, "UTF-8")
        val url = "$driveApiBase?q=$encodedQuery&fields=nextPageToken,files(id,name,size,version)&pageSize=1000"
        val out = ArrayList<RemoteFile>()
        val ids = HashMap<String, String>()
        val repeated = HashSet<String>()
        var pageToken: String? = null
        do {
            val page = pageToken?.let { "$url&pageToken=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: url
            val res = driveListPage(page, token)
            for (element in res.arr("files") ?: throw NonRetryableBridgeException("Drive list: missing files")) {
                if (!element.isJsonObject) continue
                val obj = element.asJsonObject
                val name = obj.str("name") ?: continue
                val path = "$dir/$name"
                out.add(RemoteFile(path = path, size = obj.str("size")?.toLongOrNull() ?: 0L, etag = "dv${obj.long("version") ?: 0L}"))
                obj.str("id")?.let { if (ids.put(path, it) != null) repeated.add(path) }
            }
            pageToken = res.str("nextPageToken")
        } while (pageToken != null)
        if (isPacksFolder(dir)) {
            // Packs never change, so their ids can be kept: no `locate` call per pack. A name that
            // appears twice is left to the bridge, which knows the registered copy.
            for ((path, id) in ids) if (path !in repeated) fileIds.putIfAbsent(path, id)
        }
        return out
    }

    /** Drive `files.list` GET retrying on 5xx/429/IOException and refreshing the token once on 401. */
    private fun driveListPage(url: String, initialToken: String): JsonObject {
        var token = initialToken
        var refreshed = false
        var lastError: IOException? = null
        for (attempt in 0 until MAX_ATTEMPTS) {
            try {
                val request = HttpRequest.newBuilder(URI.create(url))
                    .header("Authorization", "Bearer $token")
                    .timeout(REQUEST_TIMEOUT)
                    .GET()
                    .build()
                val response = sendBytes(request)
                val status = response.statusCode()
                return when {
                    status == 200 -> {
                        val parsed = try {
                            parseJson(String(response.body(), StandardCharsets.UTF_8))
                        } catch (e: JsonParseException) {
                            throw NonRetryableBridgeException("Drive list returned non-JSON", e)
                        }
                        parsed.takeIf { it.isJsonObject }?.asJsonObject
                            ?: throw NonRetryableBridgeException("Drive list: not an object")
                    }
                    status == 401 -> throw DriveUnauthorizedException("Drive list HTTP $status")
                    status == 429 || status in 500..599 -> throw IOException("Drive list HTTP $status")
                    else -> throw NonRetryableBridgeException("Drive list HTTP $status")
                }
            } catch (e: DriveUnauthorizedException) {
                if (refreshed) throw e
                refreshed = true
                token = accessToken(forceRefresh = true) ?: throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt < MAX_ATTEMPTS - 1) sleeper(RETRY_BACKOFFS_MILLIS[attempt])
            }
        }
        throw lastError ?: IOException("Drive list failed")
    }

    override fun delete(path: String) {
        flushRegistrations()
        fileIds.remove(path)
        call("delete", mapOf("path" to path))
    }

    override fun quota(): Quota {
        val res = call("ping", emptyMap())
        val total = res.long("total")
            ?: throw IOException("Google bridge ping: missing total")
        val used = res.long("used")
            ?: throw IOException("Google bridge ping: missing used")
        return Quota(totalBytes = total, usedBytes = used)
    }

    override fun serverTimeMillis(): Long {
        synchronized(clockLock) {
            val now = System.currentTimeMillis()
            if (!hasClockSample || now - lastPingLocalMillis >= CLOCK_REFRESH_MILLIS) {
                val localBefore = System.currentTimeMillis()
                val res = call("ping", emptyMap())
                val localAfter = System.currentTimeMillis()
                val serverTime = res.long("time")
                    ?: throw IOException("Google bridge ping: missing time")
                skewMillis = serverTime - (localBefore + localAfter) / 2L
                lastPingLocalMillis = localAfter
                hasClockSample = true
            }
            return System.currentTimeMillis() + skewMillis
        }
    }

    /** Decoded base64 `data` field of a bridge `get` response. */
    private fun bridgeGetData(res: JsonObject): ByteArray =
        decodeBase64(res.str("data") ?: throw IOException("Google bridge get: missing data"))

    private fun decodeBase64(data: String): ByteArray = try {
        Base64.getDecoder().decode(data)
    } catch (e: IllegalArgumentException) {
        throw IOException("Google bridge: invalid base64 data", e)
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
        const val SMALL_UPLOAD_MAX_BYTES = 1L shl 20
        const val MAX_REDIRECT_HOPS = 5
        /** The bridge numbers versions from 1; "1" is what its first `cas` on a path returns. */
        const val FIRST_ETAG = "1"
        val PLACEHOLDER = "{}".toByteArray(StandardCharsets.UTF_8)
        const val DOWNLOAD_SLICE = 2 shl 20
        const val DOWNLOAD_PARALLELISM = 6
        const val CLOCK_REFRESH_MILLIS = 10L * 60L * 1000L
        const val TOKEN_REFRESH_MARGIN_MILLIS = 5L * 60L * 1000L
        val RETRY_BACKOFFS_MILLIS = longArrayOf(1_000L, 3_000L)
        val REQUEST_TIMEOUT: Duration = Duration.ofMinutes(6)
        // Apps Script usually answers in 1-3 s but a cold start can take well over 20 s: waiting a bit
        // longer is cheaper than timing out and sending the whole request again.
        val QUICK_TIMEOUT: Duration = Duration.ofSeconds(45)
        val CAS_TIMEOUT: Duration = Duration.ofSeconds(90)
        const val QUICK_MAX_ATTEMPTS = 4
        // "register" is not quick: it records every uploaded pack of a sync in one call.
        val QUICK_OPS = setOf("get", "read", "list", "locate", "token", "folder", "ping", "delete")
        val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
        const val DRIVE_API_DISABLED_MESSAGE =
            "La API de Google Drive no está activada en el proyecto del puente. En el editor de Apps Script: " +
                "Servicios (+) → Drive API → Añadir, guarda y vuelve a implementar (Gestionar implementaciones → Versión nueva)."
        const val SCRIPT_MISSING_MESSAGE =
            "Google bridge: script function not found (doPost): the PermaLAN script is not in the deployed project"
        const val NON_JSON_MESSAGE =
            "Google bridge returned non-JSON (is the deployment access set to 'Anyone'?)"
    }
}
