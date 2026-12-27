// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gboxes

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.http.HttpClient
import java.nio.charset.StandardCharsets
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BoxIndexTest {

    private var server: HttpServer? = null

    @AfterEach
    fun tearDown() {
        server?.stop(0)
        server = null
    }

    @Test
    fun parseToJsonRoundTrip() {
        val index = BoxIndex(1, "folder123456", "dirId1234567", listOf("boxId1234567", "boxId_abcdefg"))
        val parsed = BoxIndex.parse(BoxIndex.toJson(index))
        assertEquals(index, parsed)
        assertEquals(listOf("dirId1234567", "boxId1234567", "boxId_abcdefg"), parsed.allIds())
    }

    @Test
    fun invalidInputsThrow() {
        val cases = mapOf(
            """{"v":2,"folder":"folder123456","dir":"dirId1234567","boxes":["boxId1234567"]}""" to "version",
            """{"v":1,"folder":"","dir":"dirId1234567","boxes":["boxId1234567"]}""" to "blank",
            """{"v":1,"dir":"dirId1234567","boxes":["boxId1234567"]}""" to "missing",
            """{"v":1,"folder":"folder123456","dir":"dirId1234567","boxes":[]}""" to "no boxes",
            """{"v":1,"folder":"folder123456","dir":"dirId1234567","boxes":["too-short"]}""" to "id",
            """{"v":1,"folder":"folder123456","dir":"dirId1234567","boxes":["bad id with spaces12345"]}""" to "id",
            """{"v":1,"folder":"folder123456","dir":"dirId1234567","boxes":["${"x".repeat(401)}"]}""" to "too long",
            "not json" to "json",
        )
        for ((json, why) in cases) {
            val e = assertFailsWith<IOException>(why) { BoxIndex.parse(json) }
            assertTrue(e.message!!.isNotEmpty(), why)
        }
        val tooMany = """{"v":1,"folder":"folder123456","dir":"dirId1234567","boxes":[${
            (1..401).joinToString(",") { n -> "\"boxId$n${"a".repeat(12 - n.toString().length)}\"" }
        }]}"""
        assertFailsWith<IOException> { BoxIndex.parse(tooMany) }
    }

    @Test
    fun fetchPublicDownloadsAndParsesIndex() {
        val index = BoxIndex(1, "folder123456", "dirId1234567", listOf("boxId1234567"))
        val seenIds = mutableListOf<String>()
        val http = startServer("/download") { exchange ->
            val query = exchange.requestURI.rawQuery ?: ""
            val id = query.split('&')
                .firstOrNull { it.startsWith("id=") }
                ?.substring(3)
            if (id != null) seenIds.add(id)
            val body = BoxIndex.toJson(index).toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(if (id == "idxBoxIndex99") 200 else 404, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }

        val fetched = BoxIndex.fetchPublic("idxBoxIndex99", http = http, baseUrl = "http://127.0.0.1:${serverPort()}")
        assertEquals(index, fetched)
        assertEquals(listOf("idxBoxIndex99"), seenIds)
    }

    @Test
    fun fetchPublicNon200Throws() {
        val http = startServer("/download") { exchange ->
            exchange.sendResponseHeaders(404, -1)
        }
        val e = assertFailsWith<IOException> {
            BoxIndex.fetchPublic("idxBoxIndex99", http = http, baseUrl = "http://127.0.0.1:${serverPort()}")
        }
        assertEquals("index not readable: HTTP 404", e.message)
    }

    private fun serverPort(): Int = server!!.address.port

    private fun startServer(path: String, handler: (HttpExchange) -> Unit): HttpClient {
        val httpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        httpServer.createContext(path) { exchange ->
            try {
                handler(exchange)
            } finally {
                exchange.close()
            }
        }
        httpServer.start()
        server = httpServer
        return HttpClient.newHttpClient()
    }
}
