// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import com.google.gson.JsonParser
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DriveBrokerTest {

    private lateinit var fake: FakeDriveBroker
    private lateinit var broker: DriveBroker

    @BeforeEach
    fun setUp() {
        fake = FakeDriveBroker()
        broker = DriveBroker(baseUrl = fake.baseUrl)
    }

    @AfterEach
    fun tearDown() {
        fake.close()
    }

    @Test
    fun startUrlIncludesPortAndChallenge() {
        val custom = DriveBroker(baseUrl = "http://broker.example")
        assertEquals(
            "http://broker.example/drive/start?port=49152&challenge=abc-123",
            custom.startUrl(49152, "abc-123"),
        )
    }

    @Test
    fun claimPostsHandoffAndVerifierAndReturnsTokens() {
        fake.handler = { req ->
            if (req.method == "POST" && req.path == "/drive/claim") {
                FakeResponse(200, """{"access_token":"at-claim","refresh_token":"rt-claim","expires_in":3600}""")
            } else {
                FakeResponse(404, """{"error":"not_found"}""")
            }
        }
        val tokens = broker.claim("handoff-1", "verifier-1")
        assertEquals("at-claim", tokens.accessToken)
        assertEquals("rt-claim", tokens.refreshToken)
        assertEquals(3600L, tokens.expiresInSeconds)

        val req = fake.requests.single()
        assertEquals("POST", req.method)
        assertEquals("/drive/claim", req.path)
        assertTrue(req.headers["content-type"]!!.startsWith("application/json"))
        val json = JsonParser.parseString(req.body).asJsonObject
        assertEquals("handoff-1", json.get("handoff").asString)
        assertEquals("verifier-1", json.get("verifier").asString)

        val printed = tokens.toString()
        assertFalse(printed.contains("at-claim"))
        assertFalse(printed.contains("rt-claim"))
        assertTrue(printed.contains("3600"))
    }

    @Test
    fun claimErrorsAreClassified() {
        val cases = listOf(
            Triple(404, """{"error":"expired"}""", DriveFailure.SIGN_IN_AGAIN),
            Triple(403, """{"error":"verifier_mismatch"}""", DriveFailure.SIGN_IN_AGAIN),
            Triple(403, """{"error":"unknown_client"}""", DriveFailure.BROKER_DOWN),
            Triple(429, """{"error":"rate_limited"}""", DriveFailure.RATE_LIMITED),
            Triple(500, "oops", DriveFailure.BROKER_DOWN),
            Triple(400, """{"error":"bad_request"}""", DriveFailure.OTHER),
        )
        for ((status, body, expected) in cases) {
            fake.handler = { FakeResponse(status, body) }
            val e = assertFailsWith<DriveAuthException> { broker.claim("handoff-1", "verifier-1") }
            assertEquals(expected, e.failure, "status=$status body=$body")
        }
    }

    @Test
    fun claimWithoutRefreshTokenIsBadResponse() {
        fake.handler = { FakeResponse(200, """{"access_token":"at-1","expires_in":3600}""") }
        val e = assertFailsWith<DriveAuthException> { broker.claim("handoff-1", "verifier-1") }
        assertEquals(DriveFailure.OTHER, e.failure)
        assertEquals("bad_response", e.code)
    }

    @Test
    fun refreshReturnsAccessTokenWithoutRefreshToken() {
        fake.handler = { FakeResponse(200, """{"access_token":"at-refresh","expires_in":1200}""") }
        val tokens = broker.refresh("rt-1")
        assertEquals("at-refresh", tokens.accessToken)
        assertNull(tokens.refreshToken)
        assertEquals(1200L, tokens.expiresInSeconds)

        val req = fake.requests.single()
        assertEquals("POST", req.method)
        assertEquals("/drive/refresh", req.path)
        assertTrue(req.headers["content-type"]!!.startsWith("application/json"))
        val json = JsonParser.parseString(req.body).asJsonObject
        assertEquals("rt-1", json.get("refresh_token").asString)
    }

    @Test
    fun refreshInvalidGrantIsSignInAgain() {
        fake.handler = { FakeResponse(400, """{"error":"invalid_grant"}""") }
        val e = assertFailsWith<DriveAuthException> { broker.refresh("rt-1") }
        assertEquals(DriveFailure.SIGN_IN_AGAIN, e.failure)
        assertEquals("invalid_grant", e.code)
    }

    @Test
    fun refresh502GoogleUnreachableIsBrokerDown() {
        fake.handler = { FakeResponse(502, """{"error":"google_unreachable"}""") }
        val e = assertFailsWith<DriveAuthException> { broker.refresh("rt-1") }
        assertEquals(DriveFailure.BROKER_DOWN, e.failure)
        assertEquals("google_unreachable", e.code)
    }

    @Test
    fun refresh503IsBrokerDown() {
        fake.handler = { FakeResponse(503, "Service Unavailable") }
        val e = assertFailsWith<DriveAuthException> { broker.refresh("rt-1") }
        assertEquals(DriveFailure.BROKER_DOWN, e.failure)
    }

    @Test
    fun refresh429IsRateLimited() {
        fake.handler = { FakeResponse(429, """{"error":"rate_limited"}""") }
        val e = assertFailsWith<DriveAuthException> { broker.refresh("rt-1") }
        assertEquals(DriveFailure.RATE_LIMITED, e.failure)
        assertEquals("rate_limited", e.code)
    }

    @Test
    fun refresh403UnknownClientIsBrokerDown() {
        fake.handler = { FakeResponse(403, """{"error":"unknown_client"}""") }
        val e = assertFailsWith<DriveAuthException> { broker.refresh("rt-1") }
        assertEquals(DriveFailure.BROKER_DOWN, e.failure)
        assertEquals("unknown_client", e.code)
    }

    @Test
    fun refreshWithUnparsableJsonOrMissingTokenIsBadResponse() {
        fake.handler = { FakeResponse(200, "<html>not json</html>") }
        var e = assertFailsWith<DriveAuthException> { broker.refresh("rt-1") }
        assertEquals(DriveFailure.OTHER, e.failure)
        assertEquals("bad_response", e.code)

        fake.handler = { FakeResponse(200, """{"expires_in":3600}""") }
        e = assertFailsWith<DriveAuthException> { broker.refresh("rt-1") }
        assertEquals(DriveFailure.OTHER, e.failure)
        assertEquals("bad_response", e.code)
    }

    @Test
    fun refusedConnectionIsBrokerDown() {
        val refused = DriveBroker(baseUrl = "http://127.0.0.1:1", timeout = Duration.ofSeconds(5))
        val refreshError = assertFailsWith<DriveAuthException> { refused.refresh("rt-1") }
        assertEquals(DriveFailure.BROKER_DOWN, refreshError.failure)
        assertEquals("unreachable", refreshError.code)
        assertTrue(refreshError.cause is IOException)

        val claimError = assertFailsWith<DriveAuthException> { refused.claim("handoff-1", "verifier-1") }
        assertEquals(DriveFailure.BROKER_DOWN, claimError.failure)
        assertEquals("unreachable", claimError.code)
    }

    @Test
    fun timeoutIsBrokerDownUnreachable() {
        fake.handler = {
            Thread.sleep(2_000)
            FakeResponse(200, """{"access_token":"at-late","expires_in":60}""")
        }
        val impatient = DriveBroker(baseUrl = fake.baseUrl, timeout = Duration.ofMillis(250))
        val e = assertFailsWith<DriveAuthException> { impatient.refresh("rt-1") }
        assertEquals(DriveFailure.BROKER_DOWN, e.failure)
        assertEquals("unreachable", e.code)
    }

    @Test
    fun healthyIsTrueWhenHealthAnswersOk() {
        fake.handler = { FakeResponse(200, "ok", contentType = "text/plain") }
        assertTrue(broker.healthy())
        val req = fake.requests.single()
        assertEquals("GET", req.method)
        assertEquals("/health", req.path)
    }

    @Test
    fun healthyIsFalseOn500OrNonOkBody() {
        fake.handler = { FakeResponse(500, "error") }
        assertFalse(broker.healthy())
        fake.handler = { FakeResponse(200, "something else") }
        assertFalse(broker.healthy())
    }

    @Test
    fun healthyIsFalseWhenConnectionIsRefused() {
        val refused = DriveBroker(baseUrl = "http://127.0.0.1:1", timeout = Duration.ofSeconds(5))
        assertFalse(refused.healthy())
    }

    @Test
    fun defaultBaseUrlHonoursSystemProperty() {
        val original = System.getProperty("permalan.drive.broker")
        try {
            System.clearProperty("permalan.drive.broker")
            assertEquals(DriveBroker.DEFAULT_URL, DriveBroker.defaultBaseUrl())

            System.setProperty("permalan.drive.broker", "  https://broker.example/ ")
            assertEquals("https://broker.example", DriveBroker.defaultBaseUrl())

            System.setProperty("permalan.drive.broker", "   ")
            assertEquals(DriveBroker.DEFAULT_URL, DriveBroker.defaultBaseUrl())

            System.setProperty("permalan.drive.broker", "http://127.0.0.1:9999")
            assertEquals("http://127.0.0.1:9999", DriveBroker().baseUrl)
        } finally {
            if (original == null) {
                System.clearProperty("permalan.drive.broker")
            } else {
                System.setProperty("permalan.drive.broker", original)
            }
        }
    }

    @Test
    fun clientHeaderIsSentOnlyWhenClientPropertyIsSet() {
        val original = System.getProperty("permalan.drive.client")
        try {
            System.clearProperty("permalan.drive.client")
            fake.handler = { FakeResponse(200, """{"access_token":"at-1","expires_in":60}""") }
            broker.refresh("rt-1")
            assertNull(fake.requests.last().headers["x-permalan-client"])

            System.setProperty("permalan.drive.client", "mod-1.3.0")
            broker.refresh("rt-1")
            assertEquals("mod-1.3.0", fake.requests.last().headers["x-permalan-client"])
        } finally {
            if (original == null) {
                System.clearProperty("permalan.drive.client")
            } else {
                System.setProperty("permalan.drive.client", original)
            }
        }
    }

    @Test
    fun classifyMapsStatusAndCode() {
        assertEquals(DriveFailure.RATE_LIMITED, DriveBroker.classify(429, "rate_limited"))
        assertEquals(DriveFailure.RATE_LIMITED, DriveBroker.classify(429, null))
        assertEquals(DriveFailure.RATE_LIMITED, DriveBroker.classify(429, "invalid_grant"))
        assertEquals(DriveFailure.BROKER_DOWN, DriveBroker.classify(500, null))
        assertEquals(DriveFailure.BROKER_DOWN, DriveBroker.classify(502, "google_unreachable"))
        assertEquals(DriveFailure.BROKER_DOWN, DriveBroker.classify(503, "invalid_grant"))
        assertEquals(DriveFailure.SIGN_IN_AGAIN, DriveBroker.classify(400, "invalid_grant"))
        assertEquals(DriveFailure.SIGN_IN_AGAIN, DriveBroker.classify(403, "verifier_mismatch"))
        assertEquals(DriveFailure.SIGN_IN_AGAIN, DriveBroker.classify(404, "expired"))
        assertEquals(DriveFailure.BROKER_DOWN, DriveBroker.classify(403, "unknown_client"))
        assertEquals(DriveFailure.OTHER, DriveBroker.classify(404, "not_found"))
        assertEquals(DriveFailure.OTHER, DriveBroker.classify(400, null))
        assertEquals(DriveFailure.OTHER, DriveBroker.classify(403, null))
    }
}
