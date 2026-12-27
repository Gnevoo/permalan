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
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Picker variant of the sign-in: with [DriveSignIn.run] `pickerFileIds`, the browser must open the
 * Google accounts URL resolved through the broker's redirect, with picker parameters appended.
 */
class DrivePickerSignInTest {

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

    private fun rawQueryParam(rawQuery: String?, name: String): String? {
        if (rawQuery.isNullOrEmpty()) return null
        for (part in rawQuery.split('&')) {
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
    fun pickerFileIdsOpenRedirectedGoogleUrlWithPickerParams() {
        val openedUrl = AtomicReference<String>()
        val challengeSeen = AtomicReference<String>()
        val claimVerified = AtomicBoolean(false)
        val browserLatch = CountDownLatch(1)

        fake.handler = { req ->
            when {
                req.method == "GET" && req.path == "/drive/start" -> {
                    challengeSeen.set(rawQueryParam(req.query, "challenge"))
                    FakeResponse(
                        303,
                        "",
                        headers = mapOf("Location" to "https://accounts.example/auth?x=1"),
                    )
                }
                req.method == "POST" && req.path == "/drive/claim" -> {
                    val json = JsonParser.parseString(req.body).asJsonObject
                    val verifier = json.get("verifier")?.asString
                    val handoff = json.get("handoff")?.asString
                    val challenge = challengeSeen.get()
                    if (verifier != null && handoff == "abc" && challenge != null &&
                        DrivePkce.challenge(verifier) == challenge
                    ) {
                        claimVerified.set(true)
                        FakeResponse(200, """{"access_token":"at-picker","refresh_token":"rt-picker","expires_in":3600}""")
                    } else {
                        FakeResponse(403, """{"error":"verifier_mismatch"}""")
                    }
                }
                else -> FakeResponse(404, """{"error":"not_found"}""")
            }
        }

        val signIn = DriveSignIn(
            broker = DriveBroker(baseUrl = fake.baseUrl),
            openBrowser = { url ->
                openedUrl.set(url)
                // The loopback port travels through the /drive/start query; recover it there.
                val recorded = fake.requests.last { it.path == "/drive/start" }
                val loopbackPort = rawQueryParam(recorded.query, "port")!!.toInt()
                browserHitLoopback(loopbackPort, "handoff=abc") { browserLatch.countDown() }
            },
        )

        val tokens = signIn.run(timeoutMs = 10_000, pickerFileIds = listOf("a1", "b2"))
        assertEquals("at-picker", tokens.accessToken)
        assertEquals("rt-picker", tokens.refreshToken)
        assertEquals(3600L, tokens.expiresInSeconds)
        assertTrue(claimVerified.get(), "claim must carry a verifier whose S256 challenge matches the /drive/start query")
        assertEquals(1, fake.requestCount("/drive/claim"))
        val url = openedUrl.get()
        assertTrue(
            url.startsWith("https://accounts.example/auth?x=1&trigger_onepick=true&allow_multiple=true&file_ids="),
            "unexpected picker URL: $url",
        )
        assertTrue(url.contains("a1%2Cb2"), "file ids must be comma-joined and URL-encoded: $url")
        assertTrue(browserLatch.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun emptyPickerFileIdsStillOpenBrokerStartUrl() {
        val openedUrl = AtomicReference<String>()
        fake.handler = { req ->
            if (req.method == "POST" && req.path == "/drive/claim" && JsonParser.parseString(req.body).asJsonObject.get("handoff")?.asString == "abc") {
                FakeResponse(200, """{"access_token":"at-plain","refresh_token":"rt-plain","expires_in":60}""")
            } else {
                FakeResponse(200, "")
            }
        }

        val signIn = DriveSignIn(
            broker = DriveBroker(baseUrl = fake.baseUrl),
            openBrowser = { url ->
                openedUrl.set(url)
                val port = rawQueryParam(URI.create(url).rawQuery, "port")!!.toInt()
                browserHitLoopback(port, "handoff=abc") { }
            },
        )

        val tokens = signIn.run(timeoutMs = 10_000, pickerFileIds = emptyList())
        assertEquals("at-plain", tokens.accessToken)
        assertEquals("/drive/start", URI.create(openedUrl.get()).path)
    }
}
