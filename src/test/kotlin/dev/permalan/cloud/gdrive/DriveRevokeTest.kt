// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DriveRevokeTest {

    private lateinit var server: HttpServer
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "drive-revoke-test").apply { isDaemon = true }
    }
    @Volatile private var status = 200
    @Volatile private var responseBody = ""
    private val method = AtomicReference<String>(null)
    private val contentType = AtomicReference<String>(null)
    private val requestBody = AtomicReference<String>(null)

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/revoke") { exchange -> handle(exchange) }
        server.start()
        System.setProperty("permalan.drive.revokeUrl", "http://127.0.0.1:${server.address.port}/revoke")
    }

    @AfterEach
    fun tearDown() {
        System.clearProperty("permalan.drive.revokeUrl")
        server.stop(0)
        executor.shutdownNow()
    }

    private fun handle(exchange: HttpExchange) {
        method.set(exchange.requestMethod)
        contentType.set(exchange.requestHeaders.getFirst("Content-Type"))
        requestBody.set(exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8))
        val bytes = responseBody.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.set("Content-Type", "application/json")
        if (bytes.isEmpty()) {
            exchange.sendResponseHeaders(status, -1)
        } else {
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        exchange.close()
    }

    @Test
    fun okAnswerTrueAndPostsTheEncodedToken() {
        status = 200
        responseBody = ""
        assertTrue(revokeGoogleToken("rt-A/B+C=d&e"))
        assertEquals("POST", method.get())
        assertEquals("application/x-www-form-urlencoded", contentType.get())
        val body = requestBody.get()
        assertTrue(body.startsWith("token="), "body should carry the token field")
        val encoded = body.removePrefix("token=")
        assertFalse(encoded.contains('/') || encoded.contains('+') || encoded.contains('=') || encoded.contains('&'))
        assertEquals("rt-A/B+C=d&e", URLDecoder.decode(encoded, StandardCharsets.UTF_8))
    }

    @Test
    fun invalidToken400CountsAsAlreadyRevoked() {
        status = 400
        responseBody = """{"error":"invalid_token","error_description":"Token has been expired or revoked."}"""
        assertTrue(revokeGoogleToken("rt-1"))
    }

    @Test
    fun otherErrorsAnswerFalse() {
        status = 500
        responseBody = "Internal Server Error"
        assertFalse(revokeGoogleToken("rt-1"))

        status = 400
        responseBody = """{"error":"invalid_request"}"""
        assertFalse(revokeGoogleToken("rt-1"))

        status = 400
        responseBody = "not json"
        assertFalse(revokeGoogleToken("rt-1"))
    }

    @Test
    fun refusedConnectionThrowsIOExceptionWithoutLeakingTheToken() {
        System.setProperty("permalan.drive.revokeUrl", "http://127.0.0.1:1/revoke")
        val secret = "rt-secret-value-123"
        val e = assertFailsWith<IOException> { revokeGoogleToken(secret) }
        assertFalse((e.message ?: "").contains(secret))
        assertFalse(e.toString().contains(secret))
    }
}
