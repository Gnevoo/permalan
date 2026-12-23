package dev.permalan.cloud.dropbox

import dev.permalan.cloud.HttpRetry
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.Quota
import dev.permalan.cloud.RemoteFile
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.Versioned
import dev.permalan.cloud.copyReporting
import dev.permalan.util.boolLenient
import dev.permalan.util.longLenient
import dev.hopline.util.obj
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
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Dropbox "App folder" backend. Relative path "w1/lease.json" maps to Dropbox path "/w1/lease.json".
 *
 * Uses OAuth 2 refresh tokens (see [DropboxAuth]) and the Dropbox HTTP API v2 over plain JDK HttpClient + Gson.
 */
class DropboxBackend(
    private val appKey: String,
    refreshToken: String,
    private val apiBase: String = "https://api.dropboxapi.com",
    private val contentBase: String = "https://content.dropboxapi.com",
    // Several packs at once: with HTTP/2 they would share one connection, and one that stalls would stop them all.
    private val http: HttpClient = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(java.time.Duration.ofSeconds(20))
        .build(),
    private val sleeper: (Long) -> Unit = Thread::sleep,
    private val singleUploadLimitBytes: Long = 150L * 1024 * 1024,
    private val chunkSizeBytes: Int = 32 * 1024 * 1024,
) : StorageBackend {

    override val id: String = "dropbox"

    /** Uploads go one by one: Dropbox refuses changes to one account that come at the same time. */
    override val downloadParallelism: Int get() = 4
    override val readsParts: Boolean get() = true

    private val apiRoot = apiBase.trimEnd('/')
    private val contentRoot = contentBase.trimEnd('/')

    private val tokenLock = Any()
    @Volatile private var cachedAccessToken: String? = null
    @Volatile private var cachedExpiresAtMillis: Long = 0L
    @Volatile private var currentRefreshToken: String = refreshToken
    @Volatile private var lastSkewMillis: Long = 0L

    // ---------------------------------------------------------------- time / tokens

    override fun serverTimeMillis(): Long = System.currentTimeMillis() + lastSkewMillis

    private fun recordSkew(response: HttpResponse<*>) {
        val date = response.headers().firstValue("Date").orElse(null) ?: return
        try {
            val serverMillis = OffsetDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toEpochMilli()
            lastSkewMillis = serverMillis - System.currentTimeMillis()
        } catch (_: Exception) {
            // Ignore malformed Date headers; keep the previous skew estimate.
            try {
                val serverMillis = ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli()
                lastSkewMillis = serverMillis - System.currentTimeMillis()
            } catch (_: Exception) {
                // ignore
            }
        }
    }

    private fun accessToken(): String {
        val now = System.currentTimeMillis()
        val cached = cachedAccessToken
        if (cached != null && now < cachedExpiresAtMillis - REFRESH_EARLY_MILLIS) return cached
        synchronized(tokenLock) {
            val nowLocked = System.currentTimeMillis()
            val cachedLocked = cachedAccessToken
            if (cachedLocked != null && nowLocked < cachedExpiresAtMillis - REFRESH_EARLY_MILLIS) {
                return cachedLocked
            }
            val tokens = refresh(http, apiRoot, appKey, currentRefreshToken)
            tokens.refreshToken?.let { currentRefreshToken = it }
            cachedAccessToken = tokens.accessToken
            cachedExpiresAtMillis = nowLocked + tokens.expiresInSeconds * 1000L
            return tokens.accessToken
        }
    }

    private fun invalidateToken(token: String) {
        synchronized(tokenLock) {
            if (cachedAccessToken == token) {
                cachedAccessToken = null
                cachedExpiresAtMillis = 0L
            }
        }
    }

    // ---------------------------------------------------------------- HTTP plumbing

    private fun <T> execute(
        bodyHandler: HttpResponse.BodyHandler<T>,
        closeBody: (T) -> Unit = {},
        retryOnServerError: Boolean = true,
        makeRequest: (token: String) -> HttpRequest,
    ): HttpResponse<T> {
        // Conditional writes (writeIfMatch with an expected rev) pass retryOnServerError = false:
        // a 5xx may come after the write was committed. Transport errors are always retried.
        return try {
            sendWithRetry(bodyHandler, closeBody, retryOnServerError, makeRequest)
        } catch (e: TokenRefreshFailed) {
            throw e.cause
        }
    }

    /** Carries a token-refresh failure past [HttpRetry], which would otherwise retry it as a transport error. */
    private class TokenRefreshFailed(override val cause: IOException) : RuntimeException(cause)

    private fun <T> sendWithRetry(
        bodyHandler: HttpResponse.BodyHandler<T>,
        closeBody: (T) -> Unit,
        retryOnServerError: Boolean,
        makeRequest: (token: String) -> HttpRequest,
    ): HttpResponse<T> {
        var refreshedOn401 = false
        var token = ""
        return HttpRetry.send(
            what = "Dropbox request",
            sleeper = sleeper,
            retryOnServerError = retryOnServerError,
            closeBody = closeBody,
            onResponse = { response ->
                recordSkew(response)
                if (response.statusCode() == 401 && !refreshedOn401) {
                    refreshedOn401 = true
                    closeBody(response.body())
                    invalidateToken(token)
                    true
                } else {
                    false
                }
            },
        ) {
            token = try {
                accessToken()
            } catch (e: IOException) {
                throw TokenRefreshFailed(e)
            }
            http.send(makeRequest(token), bodyHandler)
        }
    }

    private fun jsonPost(url: String, body: String, token: String): HttpRequest =
        HttpRequest.newBuilder(URI.create(url))
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build()

    /** Escapes non-ASCII characters as \uXXXX so the header value is pure ASCII, as Dropbox requires. */
    private fun asciiHeaderJson(json: JsonObject): String {
        val raw = json.toString()
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            if (ch.code < 0x80) {
                sb.append(ch)
            } else {
                sb.append("\\u").append(String.format(Locale.ROOT, "%04x", ch.code))
            }
        }
        return sb.toString()
    }

    private fun parseJson(bytes: ByteArray): JsonObject {
        val text = String(bytes, StandardCharsets.UTF_8)
        return try {
            val element = JsonParser.parseString(text)
            if (element.isJsonObject) element.asJsonObject else throw IOException("Dropbox returned non-object JSON")
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Dropbox returned invalid JSON", e)
        }
    }

    private fun isNotFoundBody(body: ByteArray): Boolean =
        String(body, StandardCharsets.UTF_8).contains("\"not_found\"")

    private fun errorMessage(op: String, status: Int, body: ByteArray): String {
        val snippet = String(body, StandardCharsets.UTF_8).trim().take(300)
        return "Dropbox $op failed: HTTP $status${if (snippet.isNotEmpty()) " $snippet" else ""}"
    }

    private fun ioError(op: String, response: HttpResponse<ByteArray>): IOException =
        IOException(errorMessage(op, response.statusCode(), response.body()))

    private fun dbPath(path: String): String = if (path.startsWith("/")) path else "/$path"

    private fun folderPath(prefix: String): String {
        val trimmed = prefix.trimStart('/').trimEnd('/')
        return if (trimmed.isEmpty()) "" else "/$trimmed"
    }

    // ---------------------------------------------------------------- StorageBackend

    override fun readSmall(path: String): Versioned? {
        val arg = asciiHeaderJson(JsonObject().apply { addProperty("path", dbPath(path)) })
        val response = execute(HttpResponse.BodyHandlers.ofByteArray()) { token ->
            HttpRequest.newBuilder(URI.create("$contentRoot/2/files/download"))
                .header("Authorization", "Bearer $token")
                .header("Dropbox-API-Arg", arg)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build()
        }
        return when (response.statusCode()) {
            200 -> {
                val resultHeader = response.headers().firstValue("Dropbox-API-Result").orElse(null)
                    ?: throw IOException("Dropbox readSmall: missing Dropbox-API-Result header")
                val rev = JsonParser.parseString(resultHeader).asJsonObject.get("rev")?.asString
                    ?: throw IOException("Dropbox readSmall: Dropbox-API-Result missing rev")
                Versioned(response.body(), rev)
            }
            409 -> if (isNotFoundBody(response.body())) null else throw ioError("readSmall", response)
            else -> throw ioError("readSmall", response)
        }
    }

    override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
        val mode = if (expectedEtag == null) {
            JsonObject().apply { addProperty(".tag", "add") }
        } else {
            JsonObject().apply {
                addProperty(".tag", "update")
                addProperty("update", expectedEtag)
            }
        }
        val arg = asciiHeaderJson(JsonObject().apply {
            addProperty("path", dbPath(path))
            add("mode", mode)
            addProperty("autorename", false)
            addProperty("mute", true)
            addProperty("strict_conflict", true)
        })
        val response = execute(
            HttpResponse.BodyHandlers.ofByteArray(),
            // Conditional CAS upload (mode=update): a 5xx response means the request DID reach the
            // server, so the write may already have been committed; retrying blindly is not safe,
            // so server errors propagate to the caller. Transport IOExceptions (no response at
            // all) are still retried by execute. The create-only "add" path keeps the 5xx retry:
            // if the first attempt committed, the retry fails with a 409 conflict, a valid CAS
            // outcome. Non-CAS calls (plain overwrite upload, reads, deletes) also keep it.
            retryOnServerError = expectedEtag == null,
        ) { token ->
            HttpRequest.newBuilder(URI.create("$contentRoot/2/files/upload"))
                .header("Authorization", "Bearer $token")
                .header("Dropbox-API-Arg", arg)
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
                .build()
        }
        return when (response.statusCode()) {
            200 -> {
                val rev = parseJson(response.body()).get("rev")?.asString
                    ?: throw IOException("Dropbox writeIfMatch: response missing rev")
                CasResult.Ok(rev)
            }
            409 -> CasResult.Conflict(currentRev(path))
            else -> throw ioError("writeIfMatch", response)
        }
    }

    private fun currentRev(path: String): String? {
        val body = JsonObject().apply { addProperty("path", dbPath(path)) }.toString()
        val response = execute(HttpResponse.BodyHandlers.ofByteArray()) { token ->
            jsonPost("$apiRoot/2/files/get_metadata", body, token)
        }
        return when (response.statusCode()) {
            200 -> parseJson(response.body()).get("rev")?.asString
            409 -> null
            else -> throw ioError("get_metadata", response)
        }
    }

    override fun upload(path: String, file: Path, progress: (Long) -> Unit) {
        val total = Files.size(file)
        if (total <= singleUploadLimitBytes) {
            val arg = asciiHeaderJson(JsonObject().apply {
                addProperty("path", dbPath(path))
                add("mode", JsonObject().apply { addProperty(".tag", "overwrite") })
                addProperty("autorename", false)
                addProperty("mute", true)
            })
            val response = execute(HttpResponse.BodyHandlers.ofByteArray()) { token ->
                HttpRequest.newBuilder(URI.create("$contentRoot/2/files/upload"))
                    .header("Authorization", "Bearer $token")
                    .header("Dropbox-API-Arg", arg)
                    .header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofFile(file))
                    .build()
            }
            if (response.statusCode() != 200) throw ioError("upload", response)
            progress(total)
            return
        }
        if (chunkSizeBytes <= 0) throw IOException("Dropbox chunk size must be positive")

        val firstLength = minOf(chunkSizeBytes.toLong(), total).toInt()
        val firstChunk = readChunk(file, 0L, firstLength)
        val startResponse = contentPost(
            "upload_session/start",
            asciiHeaderJson(JsonObject().apply { addProperty("close", false) }),
            firstChunk,
        )
        if (startResponse.statusCode() != 200) throw ioError("upload_session/start", startResponse)
        val sessionId = parseJson(startResponse.body()).get("session_id")?.asString
            ?: throw IOException("Dropbox upload_session/start: response missing session_id")

        var offset = firstChunk.size.toLong()
        progress(offset)

        while (total - offset > chunkSizeBytes) {
            val chunk = readChunk(file, offset, chunkSizeBytes)
            val arg = asciiHeaderJson(JsonObject().apply {
                add("cursor", JsonObject().apply {
                    addProperty("session_id", sessionId)
                    addProperty("offset", offset)
                })
                addProperty("close", false)
            })
            val appendResponse = contentPost("upload_session/append_v2", arg, chunk)
            if (appendResponse.statusCode() != 200) {
                throw ioError("upload_session/append_v2", appendResponse)
            }
            offset += chunk.size
            progress(offset)
        }

        val lastLength = (total - offset).toInt()
        val lastChunk = if (lastLength > 0) readChunk(file, offset, lastLength) else ByteArray(0)
        val finishArg = asciiHeaderJson(JsonObject().apply {
            add("cursor", JsonObject().apply {
                addProperty("session_id", sessionId)
                addProperty("offset", offset)
            })
            add("commit", JsonObject().apply {
                addProperty("path", dbPath(path))
                addProperty("mode", "overwrite")
                addProperty("autorename", false)
                addProperty("mute", true)
            })
        })
        val finishResponse = contentPost("upload_session/finish", finishArg, lastChunk)
        if (finishResponse.statusCode() != 200) throw ioError("upload_session/finish", finishResponse)
        offset += lastChunk.size
        progress(offset)
    }

    private fun contentPost(endpoint: String, asciiArg: String, body: ByteArray): HttpResponse<ByteArray> =
        execute(HttpResponse.BodyHandlers.ofByteArray()) { token ->
            HttpRequest.newBuilder(URI.create("$contentRoot/2/files/$endpoint"))
                .header("Authorization", "Bearer $token")
                .header("Dropbox-API-Arg", asciiArg)
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build()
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

    override fun readRange(path: String, offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val arg = asciiHeaderJson(JsonObject().apply { addProperty("path", dbPath(path)) })
        val rangeEnd = offset + length.toLong() - 1
        val response = execute(HttpResponse.BodyHandlers.ofByteArray()) { token ->
            HttpRequest.newBuilder(URI.create("$contentRoot/2/files/download"))
                .header("Authorization", "Bearer $token")
                .header("Dropbox-API-Arg", arg)
                .header("Range", "bytes=$offset-$rangeEnd")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build()
        }
        return when (response.statusCode()) {
            206 -> {
                val body = response.body()
                if (body.size > length) body.copyOf(length) else body
            }
            200 -> {
                val all = response.body()
                if (offset >= all.size) {
                    ByteArray(0)
                } else {
                    val start = offset.toInt()
                    val end = minOf(all.size.toLong(), offset + length.toLong()).toInt()
                    all.copyOfRange(start, end)
                }
            }
            416 -> ByteArray(0)
            409 -> if (isNotFoundBody(response.body())) {
                throw IOException("Dropbox file not found: $path")
            } else {
                throw ioError("readRange", response)
            }
            else -> throw ioError("readRange", response)
        }
    }

    override fun download(path: String, target: Path) {
        download(path, target, onBytes = {})
    }

    override fun download(path: String, target: Path, onBytes: (Long) -> Unit) {
        val arg = asciiHeaderJson(JsonObject().apply { addProperty("path", dbPath(path)) })
        val absoluteTarget = target.toAbsolutePath()
        val parent = absoluteTarget.parent ?: throw IOException("Target has no parent directory: $target")
        Files.createDirectories(parent)

        val response = execute(
            bodyHandler = HttpResponse.BodyHandlers.ofInputStream(),
            closeBody = { stream -> runCatching { stream.close() } },
        ) { token ->
            HttpRequest.newBuilder(URI.create("$contentRoot/2/files/download"))
                .header("Authorization", "Bearer $token")
                .header("Dropbox-API-Arg", arg)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build()
        }
        if (response.statusCode() != 200) {
            val status = response.statusCode()
            val body = response.body().use { stream -> stream.readNBytes(512) }
            if (status == 409 && isNotFoundBody(body)) throw IOException("Dropbox file not found: $path")
            throw IOException(errorMessage("download", status, body))
        }

        val temp = Files.createTempFile(parent, absoluteTarget.fileName.toString() + ".", ".part")
        try {
            response.body().use { stream ->
                copyReporting(stream, temp, onBytes)
            }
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

    override fun list(prefix: String): List<RemoteFile> {
        val result = mutableListOf<RemoteFile>()
        val firstBody = JsonObject().apply {
            addProperty("path", folderPath(prefix))
            addProperty("recursive", true)
        }.toString()
        var response = execute(HttpResponse.BodyHandlers.ofByteArray()) { token ->
            jsonPost("$apiRoot/2/files/list_folder", firstBody, token)
        }
        if (response.statusCode() == 409) {
            if (isNotFoundBody(response.body())) return emptyList()
            throw ioError("list_folder", response)
        }
        if (response.statusCode() != 200) throw ioError("list_folder", response)

        while (true) {
            val page = parseJson(response.body())
            page.getAsJsonArray("entries")?.forEach { element ->
                if (!element.isJsonObject) return@forEach
                val entry = element.asJsonObject
                if (entry.strLenient(".tag") != "file") return@forEach
                val display = entry.strLenient("path_display")
                    ?: entry.strLenient("path_lower")
                    ?: return@forEach
                val size = entry.longLenient("size") ?: 0L
                val rev = entry.strLenient("rev") ?: ""
                result.add(RemoteFile(display.trimStart('/'), size, rev))
            }
            val hasMore = page.boolLenient("has_more") ?: false
            if (!hasMore) break
            val cursor = page.strLenient("cursor") ?: break
            val continueBody = JsonObject().apply { addProperty("cursor", cursor) }.toString()
            response = execute(HttpResponse.BodyHandlers.ofByteArray()) { token ->
                jsonPost("$apiRoot/2/files/list_folder/continue", continueBody, token)
            }
            if (response.statusCode() == 409) {
                if (isNotFoundBody(response.body())) break
                throw ioError("list_folder/continue", response)
            }
            if (response.statusCode() != 200) throw ioError("list_folder/continue", response)
        }
        return result
    }

    override fun delete(path: String) {
        val body = JsonObject().apply { addProperty("path", dbPath(path)) }.toString()
        val response = execute(HttpResponse.BodyHandlers.ofByteArray()) { token ->
            jsonPost("$apiRoot/2/files/delete_v2", body, token)
        }
        when (response.statusCode()) {
            in 200..299 -> Unit
            409 -> if (isNotFoundBody(response.body())) return else throw ioError("delete_v2", response)
            else -> throw ioError("delete_v2", response)
        }
    }

    override fun quota(): Quota {
        val response = execute(HttpResponse.BodyHandlers.ofByteArray()) { token ->
            jsonPost("$apiRoot/2/users/get_space_usage", "null", token)
        }
        if (response.statusCode() != 200) throw ioError("get_space_usage", response)
        val json = parseJson(response.body())
        val used = json.longLenient("used") ?: 0L
        val allocation = json.obj("allocation")
        val allocated = allocation?.longLenient("allocated")
            ?: throw IOException("Dropbox get_space_usage: missing allocation.allocated")
        return Quota(totalBytes = allocated, usedBytes = used)
    }

    private companion object {
        const val REFRESH_EARLY_MILLIS = 60_000L
    }
}
