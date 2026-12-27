// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.dropbox

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * In-memory fake of the subset of the Dropbox HTTP API used by [DropboxBackend].
 *
 * Semantics mirrored from Dropbox:
 *  - paths are case-insensitive, stored keyed by lowercased path;
 *  - revisions are a global counter rendered as a string;
 *  - `add` fails 409 when the file exists, `update` fails 409 when the rev does not match,
 *    `overwrite` always succeeds;
 *  - download honours `Range` (206 / 416);
 *  - list_folder pages files 2 at a time with has_more + cursor;
 *  - every endpoint except /oauth2/token requires `Authorization: Bearer at-*`.
 */
class FakeDropboxServer : AutoCloseable {

    companion object {
        const val CLIENT_ID = "test-app-key"
        const val PAGE_SIZE = 2
    }

    private data class StoredFile(val bytes: ByteArray, val rev: String, val displayPath: String)

    private class Session {
        val bytes = ByteArrayOutputStream()
    }

    private data class Spec(
        val status: Int,
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
        val contentType: String = "application/json",
    )

    private val lock = Any()
    private val files = HashMap<String, StoredFile>()
    private val sessions = HashMap<String, Session>()
    private val pendingPages = HashMap<String, List<StoredFile>>()
    private val revCounter = AtomicLong(0)
    private val tokenCounter = AtomicInteger(0)
    private val sessionCounter = AtomicInteger(0)
    private val cursorCounter = AtomicInteger(0)
    private val rateLimitRemaining = AtomicInteger(0)

    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "fake-dropbox").apply { isDaemon = true }
    }
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    /** Base URL for both the API and content hosts (the fake serves both on one port). */
    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

    /** Reject the next [n] authenticated API calls with 429 and `Retry-After: 0`. */
    fun rateLimitNextRequests(n: Int) {
        rateLimitRemaining.set(n)
    }

    /** Access token value that will be rejected once with 401 (e.g. "at-1"). */
    @Volatile var rejectOnceToken: String? = null

    @Volatile var totalQuota: Long = 1_000_000_000L

    /** When true, download ignores Range and always returns 200 with the full body. */
    @Volatile var ignoreRange: Boolean = false

    val tokenRequestCount: Int get() = tokenCounter.get()

    init {
        server.executor = executor
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }

    // ---------------------------------------------------------------- test inspection helpers

    fun storedBytes(path: String): ByteArray? = synchronized(lock) {
        files[normalizeKey(path)]?.bytes?.copyOf()
    }

    fun storedRev(path: String): String? = synchronized(lock) {
        files[normalizeKey(path)]?.rev
    }

    fun fileCount(): Int = synchronized(lock) { files.size }

    fun seedFile(path: String, bytes: ByteArray): String = synchronized(lock) {
        val key = normalizeKey(path)
        val rev = revCounter.incrementAndGet().toString()
        files[key] = StoredFile(bytes.copyOf(), rev, normalizeDisplay(path))
        rev
    }

    // ---------------------------------------------------------------- request dispatch

    private fun handle(exchange: HttpExchange) {
        try {
            // HttpServer sets a standard Date header on every response (current time).
            exchange.responseHeaders.set(
                "Date",
                DateTimeFormatter.RFC_1123_DATE_TIME.format(OffsetDateTime.now(ZoneOffset.UTC)),
            )
            val path = exchange.requestURI.path
            val rawBody = exchange.requestBody.use { it.readAllBytes() }

            if (path == "/oauth2/token") {
                handleToken(exchange, String(rawBody, StandardCharsets.UTF_8))
                return
            }

            val auth = exchange.requestHeaders.getFirst("Authorization")
            val token = auth?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()
            if (token == null || !token.startsWith("at-")) {
                sendSpec(
                    exchange,
                    Spec(401, jsonBytes("{\"error_summary\":\"invalid_access_token/..\"}")),
                )
                return
            }
            val rejectedOnce = synchronized(lock) {
                if (rejectOnceToken != null && rejectOnceToken == token) {
                    rejectOnceToken = null
                    true
                } else {
                    false
                }
            }
            if (rejectedOnce) {
                sendSpec(
                    exchange,
                    Spec(401, jsonBytes("{\"error_summary\":\"expired_access_token/..\"}")),
                )
                return
            }
            val limited = rateLimitRemaining.getAndUpdate { if (it > 0) it - 1 else 0 }
            if (limited > 0) {
                sendSpec(
                    exchange,
                    Spec(
                        429,
                        jsonBytes("{\"error_summary\":\"too_many_requests/..\"}"),
                        headers = mapOf("Retry-After" to "0"),
                    ),
                )
                return
            }

            val argHeader = exchange.requestHeaders.getFirst("Dropbox-API-Arg")
            when (path) {
                "/2/files/download" ->
                    handleDownload(exchange, parseArg(argHeader), exchange.requestHeaders.getFirst("Range"))
                "/2/files/upload" -> handleUpload(exchange, parseArg(argHeader), rawBody)
                "/2/files/get_metadata" -> handleGetMetadata(exchange, rawBody)
                "/2/files/list_folder" -> handleListFolder(exchange, rawBody)
                "/2/files/list_folder/continue" -> handleListContinue(exchange, rawBody)
                "/2/files/delete_v2" -> handleDelete(exchange, rawBody)
                "/2/users/get_space_usage" -> handleSpaceUsage(exchange)
                "/2/files/upload_session/start" -> handleSessionStart(exchange, rawBody)
                "/2/files/upload_session/append_v2" -> handleSessionAppend(exchange, parseArg(argHeader), rawBody)
                "/2/files/upload_session/finish" -> handleSessionFinish(exchange, parseArg(argHeader), rawBody)
                else -> sendSpec(exchange, Spec(404, jsonBytes("{\"error_summary\":\"unknown_endpoint/..\"}")))
            }
        } catch (e: Throwable) {
            System.err.println("FakeDropboxServer error: ${e.javaClass.simpleName}: ${e.message}")
            runCatching {
                sendSpec(exchange, Spec(500, jsonBytes("{\"error_summary\":\"server_error/..\"}")))
            }
        } finally {
            runCatching { exchange.close() }
        }
    }

    private fun parseArg(header: String?): JsonObject {
        if (header.isNullOrEmpty()) return JsonObject()
        val element = JsonParser.parseString(header)
        return if (element.isJsonObject) element.asJsonObject else JsonObject()
    }

    private fun parseBodyJson(rawBody: ByteArray): JsonObject {
        val text = String(rawBody, StandardCharsets.UTF_8).trim()
        if (text.isEmpty() || text == "null") return JsonObject()
        val element = JsonParser.parseString(text)
        return if (element.isJsonObject) element.asJsonObject else JsonObject()
    }

    // ---------------------------------------------------------------- oauth2/token

    private fun handleToken(exchange: HttpExchange, body: String) {
        val form = parseForm(body)
        if (form["client_id"] != CLIENT_ID) {
            sendSpec(exchange, Spec(400, jsonBytes("{\"error\":\"invalid_client\"}")))
            return
        }
        val grantType = form["grant_type"]
        val valid = when (grantType) {
            "authorization_code" ->
                !form["code"].isNullOrEmpty() &&
                    !form["code_verifier"].isNullOrEmpty() &&
                    !form["redirect_uri"].isNullOrEmpty()
            "refresh_token" -> !form["refresh_token"].isNullOrEmpty()
            else -> false
        }
        if (!valid) {
            sendSpec(exchange, Spec(400, jsonBytes("{\"error\":\"invalid_request\"}")))
            return
        }
        val n = tokenCounter.incrementAndGet()
        val response = "{" +
            "\"access_token\":\"at-$n\"," +
            "\"token_type\":\"bearer\"," +
            "\"expires_in\":14400," +
            "\"refresh_token\":\"rt-$n\"," +
            "\"scope\":\"account_info.read files.metadata.read files.content.read files.content.write\"" +
            "}"
        sendSpec(exchange, Spec(200, jsonBytes(response)))
    }

    private fun parseForm(body: String): Map<String, String> {
        val result = HashMap<String, String>()
        if (body.isEmpty()) return result
        for (part in body.split('&')) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            val key = if (idx >= 0) part.substring(0, idx) else part
            val value = if (idx >= 0) part.substring(idx + 1) else ""
            result[URLDecoder.decode(key, StandardCharsets.UTF_8)] =
                URLDecoder.decode(value, StandardCharsets.UTF_8)
        }
        return result
    }

    // ---------------------------------------------------------------- download

    private fun handleDownload(exchange: HttpExchange, arg: JsonObject, rangeHeader: String?) {
        val path = arg.get("path")?.takeIf { it.isJsonPrimitive }?.asString
        if (path.isNullOrEmpty()) {
            sendSpec(exchange, Spec(400, jsonBytes("{\"error_summary\":\"bad_request/..\"}")))
            return
        }
        val file = synchronized(lock) { files[normalizeKey(path)] }
        if (file == null) {
            sendNotFound(exchange)
            return
        }
        val meta = metadataJson(file)
        exchange.responseHeaders.set("Dropbox-API-Result", asciiEscape(meta.toString()))

        val range = if (ignoreRange) null else parseRange(rangeHeader)
        if (range == null) {
            sendSpec(exchange, Spec(200, file.bytes.copyOf(), contentType = "application/octet-stream"))
            return
        }
        val (start, requestedEnd) = range
        if (start >= file.bytes.size.toLong() || start < 0) {
            sendSpec(
                exchange,
                Spec(416, jsonBytes("{\"error_summary\":\"range_not_satisfiable/..\"}")),
            )
            return
        }
        val actualEnd = minOf(requestedEnd, file.bytes.size.toLong() - 1).toInt()
        val slice = file.bytes.copyOfRange(start.toInt(), actualEnd + 1)
        exchange.responseHeaders.set("Content-Range", "bytes $start-$actualEnd/${file.bytes.size}")
        sendSpec(exchange, Spec(206, slice, contentType = "application/octet-stream"))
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

    // ---------------------------------------------------------------- upload / get_metadata

    private fun handleUpload(exchange: HttpExchange, arg: JsonObject, body: ByteArray) {
        val path = arg.get("path")?.takeIf { it.isJsonPrimitive }?.asString
        if (path.isNullOrEmpty()) {
            sendSpec(exchange, Spec(400, jsonBytes("{\"error_summary\":\"bad_request/..\"}")))
            return
        }
        val mode = arg.get("mode")?.takeIf { it.isJsonObject }?.asJsonObject
        val tag = mode?.get(".tag")?.takeIf { it.isJsonPrimitive }?.asString
        val expectedRev = mode?.get("update")?.takeIf { it.isJsonPrimitive }?.asString
        val key = normalizeKey(path)

        val spec: Spec = synchronized(lock) {
            when (tag) {
                "add" -> {
                    if (files.containsKey(key)) {
                        conflictSpec()
                    } else {
                        val file = commitLocked(key, path, body)
                        Spec(200, jsonBytes(metadataJson(file).toString()))
                    }
                }
                "update" -> {
                    val existing = files[key]
                    if (existing == null || existing.rev != expectedRev) {
                        conflictSpec()
                    } else {
                        val file = commitLocked(key, path, body)
                        Spec(200, jsonBytes(metadataJson(file).toString()))
                    }
                }
                "overwrite" -> {
                    val file = commitLocked(key, path, body)
                    Spec(200, jsonBytes(metadataJson(file).toString()))
                }
                else -> Spec(400, jsonBytes("{\"error_summary\":\"bad_mode/..\"}"))
            }
        }
        sendSpec(exchange, spec)
    }

    private fun conflictSpec(): Spec =
        Spec(409, jsonBytes("{\"error_summary\":\"path/conflict/file/..\"}"))

    private fun commitLocked(key: String, path: String, body: ByteArray): StoredFile {
        val rev = revCounter.incrementAndGet().toString()
        val file = StoredFile(body.copyOf(), rev, normalizeDisplay(path))
        files[key] = file
        return file
    }

    private fun handleGetMetadata(exchange: HttpExchange, rawBody: ByteArray) {
        val path = parseBodyJson(rawBody).get("path")?.takeIf { it.isJsonPrimitive }?.asString
        if (path.isNullOrEmpty()) {
            sendSpec(exchange, Spec(400, jsonBytes("{\"error_summary\":\"bad_request/..\"}")))
            return
        }
        val file = synchronized(lock) { files[normalizeKey(path)] }
        if (file == null) {
            sendNotFound(exchange)
        } else {
            sendSpec(exchange, Spec(200, jsonBytes(metadataJson(file).toString())))
        }
    }

    // ---------------------------------------------------------------- list_folder

    private fun handleListFolder(exchange: HttpExchange, rawBody: ByteArray) {
        val json = parseBodyJson(rawBody)
        val folder = json.get("path")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        val normalized = folder.trimEnd('/').lowercase(Locale.ROOT)
        val matches: List<StoredFile>? = synchronized(lock) {
            val entries = files.entries.sortedBy { it.key }
            if (normalized.isEmpty()) {
                entries.map { it.value }
            } else {
                val prefix = "$normalized/"
                val found = entries.filter { it.key.startsWith(prefix) || it.key == normalized }.map { it.value }
                if (found.isEmpty()) null else found
            }
        }
        if (matches == null) {
            sendNotFound(exchange)
            return
        }
        sendSpec(exchange, buildPage(matches))
    }

    private fun handleListContinue(exchange: HttpExchange, rawBody: ByteArray) {
        val cursor = parseBodyJson(rawBody).get("cursor")?.takeIf { it.isJsonPrimitive }?.asString
        val remaining = if (cursor == null) null else synchronized(lock) { pendingPages.remove(cursor) }
        if (remaining == null) {
            sendSpec(exchange, Spec(409, jsonBytes("{\"error_summary\":\"reset/..\"}")))
            return
        }
        sendSpec(exchange, buildPage(remaining))
    }

    private fun buildPage(matches: List<StoredFile>): Spec {
        val page = matches.take(PAGE_SIZE)
        val rest = matches.drop(PAGE_SIZE)
        val cursor = "cursor-${cursorCounter.incrementAndGet()}"
        if (rest.isNotEmpty()) {
            synchronized(lock) { pendingPages[cursor] = rest }
        }
        val entries = page.joinToString(",") { metadataJson(it).toString() }
        val response = "{" +
            "\"entries\":[$entries]," +
            "\"cursor\":\"$cursor\"," +
            "\"has_more\":${rest.isNotEmpty()}" +
            "}"
        return Spec(200, jsonBytes(response))
    }

    // ---------------------------------------------------------------- delete / space usage

    private fun handleDelete(exchange: HttpExchange, rawBody: ByteArray) {
        val path = parseBodyJson(rawBody).get("path")?.takeIf { it.isJsonPrimitive }?.asString
        if (path.isNullOrEmpty()) {
            sendSpec(exchange, Spec(400, jsonBytes("{\"error_summary\":\"bad_request/..\"}")))
            return
        }
        val removed = synchronized(lock) { files.remove(normalizeKey(path)) }
        if (removed == null) {
            sendNotFound(exchange)
        } else {
            sendSpec(exchange, Spec(200, jsonBytes("{\"metadata\":${metadataJson(removed)}}")))
        }
    }

    private fun handleSpaceUsage(exchange: HttpExchange) {
        val used = synchronized(lock) { files.values.sumOf { it.bytes.size.toLong() } }
        val response = "{\"used\":$used,\"allocation\":{\".tag\":\"individual\",\"allocated\":$totalQuota}}"
        sendSpec(exchange, Spec(200, jsonBytes(response)))
    }

    // ---------------------------------------------------------------- upload sessions

    private fun handleSessionStart(exchange: HttpExchange, body: ByteArray) {
        val sessionId = "s-${sessionCounter.incrementAndGet()}"
        synchronized(lock) {
            val session = Session()
            session.bytes.write(body)
            sessions[sessionId] = session
        }
        sendSpec(exchange, Spec(200, jsonBytes("{\"session_id\":\"$sessionId\"}")))
    }

    private fun cursorOf(arg: JsonObject): Pair<String?, Long> {
        val cursor = arg.get("cursor")?.takeIf { it.isJsonObject }?.asJsonObject
        val sessionId = cursor?.get("session_id")?.takeIf { it.isJsonPrimitive }?.asString
        val offset = cursor?.get("offset")?.takeIf { it.isJsonPrimitive }?.asLong ?: -1L
        return Pair(sessionId, offset)
    }

    private fun appendToSession(exchange: HttpExchange, arg: JsonObject, body: ByteArray): Pair<String?, Session?> {
        val (sessionId, offset) = cursorOf(arg)
        val result: Pair<String?, Session?> = synchronized(lock) {
            val session = if (sessionId == null) null else sessions[sessionId]
            if (session == null || offset != session.bytes.size().toLong()) {
                Pair("offset", null)
            } else {
                session.bytes.write(body)
                Pair(null, session)
            }
        }
        if (result.second == null) {
            sendSpec(exchange, Spec(409, jsonBytes("{\"error_summary\":\"incorrect_offset/..\"}")))
        }
        return result
    }

    private fun handleSessionAppend(exchange: HttpExchange, arg: JsonObject, body: ByteArray) {
        val (error, session) = appendToSession(exchange, arg, body)
        if (session == null && error != null) return
        sendSpec(exchange, Spec(200, ByteArray(0)))
    }

    private fun handleSessionFinish(exchange: HttpExchange, arg: JsonObject, body: ByteArray) {
        val (error, session) = appendToSession(exchange, arg, body)
        if (session == null && error != null) return
        val commit = arg.get("commit")?.takeIf { it.isJsonObject }?.asJsonObject
        val path = commit?.get("path")?.takeIf { it.isJsonPrimitive }?.asString
        if (path.isNullOrEmpty()) {
            sendSpec(exchange, Spec(400, jsonBytes("{\"error_summary\":\"bad_commit/..\"}")))
            return
        }
        val (sessionId, _) = cursorOf(arg)
        val bytes = session!!.bytes.toByteArray()
        val file = synchronized(lock) {
            if (sessionId != null) sessions.remove(sessionId)
            commitLocked(normalizeKey(path), path, bytes)
        }
        sendSpec(exchange, Spec(200, jsonBytes(metadataJson(file).toString())))
    }

    // ---------------------------------------------------------------- helpers

    private fun normalizeKey(path: String): String {
        val withSlash = if (path.startsWith("/")) path else "/$path"
        return withSlash.lowercase(Locale.ROOT)
    }

    private fun normalizeDisplay(path: String): String = if (path.startsWith("/")) path else "/$path"

    private fun metadataJson(file: StoredFile): JsonObject {
        val display = file.displayPath
        val lower = normalizeKey(display)
        val name = display.substringAfterLast('/')
        return JsonObject().apply {
            addProperty(".tag", "file")
            addProperty("name", name)
            addProperty("path_display", display)
            addProperty("path_lower", lower)
            addProperty("size", file.bytes.size.toLong())
            addProperty("rev", file.rev)
            addProperty("id", "id:fake-${lower.hashCode()}")
        }
    }

    private fun sendNotFound(exchange: HttpExchange) {
        sendSpec(
            exchange,
            Spec(
                409,
                jsonBytes(
                    "{\"error_summary\":\"path/not_found/..\"," +
                        "\"error\":{\".tag\":\"path\",\"path\":{\".tag\":\"not_found\"}}}",
                ),
            ),
        )
    }

    private fun jsonBytes(text: String): ByteArray = text.toByteArray(StandardCharsets.UTF_8)

    private fun asciiEscape(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (ch.code < 0x80) sb.append(ch)
            else sb.append("\\u").append(String.format(Locale.ROOT, "%04x", ch.code))
        }
        return sb.toString()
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
