// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Optional
import javax.net.ssl.SSLSession

class HttpRetryTest {
    private fun headers(retryAfter: String?): HttpHeaders = HttpHeaders.of(
        if (retryAfter == null) emptyMap() else mapOf("Retry-After" to listOf(retryAfter)),
    ) { _, _ -> true }

    //? if >=1.17 {
    private inner class Resp(private val status: Int, retryAfter: String? = null) : HttpResponse<String> {
        private val headers = headers(retryAfter)
        override fun statusCode() = status
        override fun request(): HttpRequest = HttpRequest.newBuilder(URI.create("http://x")).build()
        override fun previousResponse(): Optional<HttpResponse<String>> = Optional.empty()
        override fun headers() = headers
        override fun body() = "body"
        override fun sslSession(): Optional<SSLSession> = Optional.empty()
        override fun uri(): URI = URI.create("http://x")
        override fun version() = HttpClient.Version.HTTP_1_1
    }
    //?} else {
    /*private fun Resp(status: Int, retryAfter: String? = null) = HttpResponse(status, "body", headers(retryAfter))
    *///?}

    private val sleeps = mutableListOf<Long>()

    private fun run(
        responses: List<Any>,
        retryOnServerError: Boolean = true,
        onResponse: (HttpResponse<String>) -> Boolean = { false },
    ): Pair<HttpResponse<String>, Int> {
        var calls = 0
        val result = HttpRetry.send(
            what = "test",
            sleeper = { sleeps += it },
            retryOnServerError = retryOnServerError,
            closeBody = {},
            onResponse = onResponse,
        ) {
            val next = responses[calls++]
            if (next is IOException) throw next
            @Suppress("UNCHECKED_CAST")
            (next as HttpResponse<String>)
        }
        return result to calls
    }

    @Test
    fun `retries transport errors and server errors with doubling backoff`() {
        val (res, calls) = run(listOf(IOException("reset"), Resp(502), Resp(200)))
        assertEquals(200, res.statusCode())
        assertEquals(3, calls)
        assertEquals(listOf(2_000L, 4_000L), sleeps)
    }

    @Test
    fun `honours Retry-After on 429 and caps a huge value without overflowing`() {
        val (res, _) = run(listOf(Resp(429, "3"), Resp(503, "9223372036854775807"), Resp(200)))
        assertEquals(200, res.statusCode())
        assertEquals(listOf(3_000L, HttpRetry.MAX_BACKOFF_MILLIS), sleeps)
    }

    @Test
    fun `conditional writes return a 5xx instead of retrying it`() {
        val (res, calls) = run(listOf(Resp(500)), retryOnServerError = false)
        assertEquals(500, res.statusCode())
        assertEquals(1, calls)
    }

    @Test
    fun `gives up after MAX_ATTEMPTS throttled responses`() {
        val e = assertThrows(IOException::class.java) { run(List(HttpRetry.MAX_ATTEMPTS) { Resp(429) }) }
        assertEquals("test failed with HTTP 429 after ${HttpRetry.MAX_ATTEMPTS} attempts", e.message)
    }

    @Test
    fun `a handled response is resent at once without sleeping`() {
        var handled = false
        val (res, calls) = run(listOf(Resp(401), Resp(200))) { r ->
            if (r.statusCode() == 401 && !handled) { handled = true; true } else false
        }
        assertEquals(200, res.statusCode())
        assertEquals(2, calls)
        assertEquals(emptyList<Long>(), sleeps)
    }
}
