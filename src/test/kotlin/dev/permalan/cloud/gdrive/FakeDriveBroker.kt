// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Canned answer from [FakeDriveBroker]. */
data class FakeResponse(
    val status: Int,
    val body: String = "",
    val contentType: String = "application/json",
    /** Extra response headers, e.g. a redirect's `Location`. */
    val headers: Map<String, String> = emptyMap(),
)

/** One request seen by [FakeDriveBroker], with header names lowercased. */
data class RecordedRequest(
    val method: String,
    val path: String,
    val query: String?,
    val body: String,
    val headers: Map<String, String>,
)

/**
 * In-memory fake of PermaLAN's Drive sign-in broker, on 127.0.0.1 with an ephemeral port.
 * Every request is recorded and answered by [handler].
 */
class FakeDriveBroker : AutoCloseable {

    @Volatile
    var handler: (RecordedRequest) -> FakeResponse = { FakeResponse(404, """{"error":"not_found"}""") }

    private val recorded = CopyOnWriteArrayList<RecordedRequest>()
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "fake-drive-broker").apply { isDaemon = true }
    }
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

    val requests: List<RecordedRequest> get() = recorded.toList()

    fun requestCount(path: String): Int = recorded.count { it.path == path }

    init {
        server.executor = executor
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }

    private fun handle(exchange: HttpExchange) {
        try {
            val headers = HashMap<String, String>()
            for ((key, values) in exchange.requestHeaders) {
                headers[key.lowercase()] = values.joinToString(",")
            }
            val body = exchange.requestBody.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
            val request = RecordedRequest(
                method = exchange.requestMethod,
                path = exchange.requestURI.path ?: "/",
                query = exchange.requestURI.rawQuery,
                body = body,
                headers = headers,
            )
            recorded.add(request)
            val response = handler(request)
            val bytes = response.body.toByteArray(StandardCharsets.UTF_8)
            for ((key, value) in response.headers) {
                exchange.responseHeaders.set(key, value)
            }
            exchange.responseHeaders.set("Content-Type", response.contentType)
            if (bytes.isEmpty()) {
                exchange.sendResponseHeaders(response.status, -1)
            } else {
                exchange.sendResponseHeaders(response.status, bytes.size.toLong())
                exchange.responseBody.use { out -> out.write(bytes) }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Throwable) {
            System.err.println("FakeDriveBroker error: ${e.javaClass.simpleName}: ${e.message}")
            runCatching { exchange.sendResponseHeaders(500, -1) }
        } finally {
            runCatching { exchange.close() }
        }
    }
}
