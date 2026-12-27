// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import com.google.gson.JsonParser
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DriveSignInTest {

    private lateinit var fake: FakeDriveBroker
    private val http: HttpClient = HttpClient.newHttpClient()

    @BeforeEach
    fun setUp() {
        fake = FakeDriveBroker()
    }

    @AfterEach
    fun tearDown() {
        fake.close()
    }

    private fun queryParam(url: String, name: String): String? {
        val query = URI.create(url).rawQuery ?: return null
        for (part in query.split('&')) {
            val idx = part.indexOf('=')
            if (idx < 0) continue
            if (part.substring(0, idx) == name) {
                return URLDecoder.decode(part.substring(idx + 1), StandardCharsets.UTF_8)
            }
        }
        return null
    }

    /** Plays the browser: on a background thread, GET the loopback callback with [query]. */
    private fun browserHitLoopback(port: Int, query: String, onResponse: (HttpResponse<String>) -> Unit) {
        Thread({
            val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/permalan/drive?$query")).GET().build()
            val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            onResponse(response)
        }, "fake-browser").apply { isDaemon = true }.start()
    }

    @Test
    fun runReturnsTokensAfterLoopbackHandoffAndClaim() {
        val challengeSeen = AtomicReference<String>()
        val claimVerified = AtomicBoolean(false)
        val claimHandoff = AtomicReference<String>()
        val otherPathStatus = AtomicInteger(0)
        val browserLatch = CountDownLatch(1)
        val browserBody = AtomicReference<String>()

        fake.handler = { req ->
            if (req.method == "POST" && req.path == "/drive/claim") {
                val json = JsonParser.parseString(req.body).asJsonObject
                val verifier = json.get("verifier")?.asString
                val handoff = json.get("handoff")?.asString
                claimHandoff.set(handoff)
                val challenge = challengeSeen.get()
                if (verifier != null && handoff == "abc" && challenge != null && DrivePkce.challenge(verifier) == challenge) {
                    claimVerified.set(true)
                    FakeResponse(200, """{"access_token":"at-signin","refresh_token":"rt-signin","expires_in":3600}""")
                } else {
                    FakeResponse(403, """{"error":"verifier_mismatch"}""")
                }
            } else {
                FakeResponse(404, """{"error":"not_found"}""")
            }
        }

        val signIn = DriveSignIn(
            broker = DriveBroker(baseUrl = fake.baseUrl),
            spanish = false,
            openBrowser = { startUrl ->
                assertEquals("/drive/start", URI.create(startUrl).path)
                val port = queryParam(startUrl, "port")!!.toInt()
                challengeSeen.set(queryParam(startUrl, "challenge"))
                Thread({
                    val other = http.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/not-the-callback")).GET().build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8),
                    )
                    otherPathStatus.set(other.statusCode())
                    val callback = http.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/permalan/drive?handoff=abc")).GET().build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8),
                    )
                    browserBody.set(callback.body())
                    browserLatch.countDown()
                }, "fake-browser").apply { isDaemon = true }.start()
            },
        )

        val tokens = signIn.run(timeoutMs = 10_000)
        assertEquals("at-signin", tokens.accessToken)
        assertEquals("rt-signin", tokens.refreshToken)
        assertEquals(3600L, tokens.expiresInSeconds)
        assertTrue(claimVerified.get(), "claim must carry a verifier whose S256 challenge matches the start URL")
        assertEquals("abc", claimHandoff.get())
        assertEquals(1, fake.requestCount("/drive/claim"))
        assertTrue(browserLatch.await(5, TimeUnit.SECONDS))
        assertTrue(browserBody.get().contains("Google Drive connected!"))
        assertEquals(404, otherPathStatus.get())
    }

    @Test
    fun accessDeniedIsSignInAgain() {
        val browserLatch = CountDownLatch(1)
        val browserBody = AtomicReference<String>()
        val signIn = DriveSignIn(
            broker = DriveBroker(baseUrl = fake.baseUrl),
            spanish = false,
            openBrowser = { startUrl ->
                val port = queryParam(startUrl, "port")!!.toInt()
                browserHitLoopback(port, "error=access_denied") { response ->
                    browserBody.set(response.body())
                    browserLatch.countDown()
                }
            },
        )
        val e = assertFailsWith<DriveAuthException> { signIn.run(timeoutMs = 10_000) }
        assertEquals(DriveFailure.SIGN_IN_AGAIN, e.failure)
        assertEquals("access_denied", e.code)
        assertEquals(0, fake.requestCount("/drive/claim"))
        assertTrue(browserLatch.await(5, TimeUnit.SECONDS))
        assertTrue(browserBody.get().contains("Sign-in did not finish") && browserBody.get().contains("access_denied"))
    }

    @Test
    fun browserErrorsAreClassified() {
        val cases = listOf(
            "error=scope_not_granted" to DriveFailure.SIGN_IN_AGAIN,
            "error=google_unreachable" to DriveFailure.BROKER_DOWN,
            "error=exchange_failed" to DriveFailure.OTHER,
            "error=no_code" to DriveFailure.OTHER,
        )
        for ((query, expected) in cases) {
            val latch = CountDownLatch(1)
            val signIn = DriveSignIn(
                broker = DriveBroker(baseUrl = fake.baseUrl),
                openBrowser = { startUrl ->
                    val port = queryParam(startUrl, "port")!!.toInt()
                    browserHitLoopback(port, query) { latch.countDown() }
                },
            )
            val e = assertFailsWith<DriveAuthException> { signIn.run(timeoutMs = 10_000) }
            assertEquals(expected, e.failure, query)
            assertEquals(query.substringAfter('='), e.code, query)
            assertTrue(latch.await(5, TimeUnit.SECONDS), query)
        }
        assertEquals(0, fake.requestCount("/drive/claim"))
    }

    @Test
    fun timeoutIsOtherTimeout() {
        val signIn = DriveSignIn(broker = DriveBroker(baseUrl = fake.baseUrl), openBrowser = {})
        val e = assertFailsWith<DriveAuthException> { signIn.run(timeoutMs = 300) }
        assertEquals(DriveFailure.OTHER, e.failure)
        assertEquals("timeout", e.code)
    }

    @Test
    fun cancelledRunIsOtherCancelled() {
        val signIn = DriveSignIn(broker = DriveBroker(baseUrl = fake.baseUrl), openBrowser = {})
        val e = assertFailsWith<DriveAuthException> { signIn.run(timeoutMs = 10_000) { true } }
        assertEquals(DriveFailure.OTHER, e.failure)
        assertEquals("cancelled", e.code)
    }
}
