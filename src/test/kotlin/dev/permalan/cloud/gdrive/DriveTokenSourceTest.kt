// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import com.google.gson.JsonParser
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DriveTokenSourceTest {

    private lateinit var fake: FakeDriveBroker
    private lateinit var broker: DriveBroker
    private var now = 1_700_000_000_000L
    private var refreshCount = 0

    @BeforeEach
    fun setUp() {
        fake = FakeDriveBroker()
        broker = DriveBroker(baseUrl = fake.baseUrl)
        now = 1_700_000_000_000L
        refreshCount = 0
        fake.handler = { req ->
            if (req.method == "POST" && req.path == "/drive/refresh") {
                val n = ++refreshCount
                FakeResponse(200, """{"access_token":"at-$n","expires_in":3600}""")
            } else {
                FakeResponse(404, """{"error":"not_found"}""")
            }
        }
    }

    @AfterEach
    fun tearDown() {
        fake.close()
    }

    private fun source(refreshToken: String = "rt-test"): DriveTokenSource =
        DriveTokenSource(refreshToken, broker) { now }

    @Test
    fun secondCallWithinExpiryDoesNotHitBroker() {
        val source = source()
        assertEquals("at-1", source.accessToken())
        assertEquals("at-1", source.accessToken())
        assertEquals(1, fake.requestCount("/drive/refresh"))
        assertNull(source.lastFailure)
    }

    @Test
    fun forceRefreshCallsBroker() {
        val source = source()
        assertEquals("at-1", source.accessToken())
        assertEquals("at-2", source.accessToken(forceRefresh = true))
        assertEquals(2, fake.requestCount("/drive/refresh"))
        assertNull(source.lastFailure)
    }

    @Test
    fun refreshHappensSixtySecondsBeforeExpiry() {
        val source = source()
        assertEquals("at-1", source.accessToken())

        now += 3600_000L - 60_000L - 1
        assertEquals("at-1", source.accessToken())
        assertEquals(1, fake.requestCount("/drive/refresh"))

        now += 1
        assertEquals("at-2", source.accessToken())
        assertEquals(2, fake.requestCount("/drive/refresh"))
    }

    @Test
    fun refreshSendsConfiguredRefreshToken() {
        source("rt-abc").accessToken()
        val req = fake.requests.single()
        assertEquals("/drive/refresh", req.path)
        val json = JsonParser.parseString(req.body).asJsonObject
        assertEquals("rt-abc", json.get("refresh_token").asString)
    }

    @Test
    fun failureSetsLastFailureAndIsRethrown() {
        val source = source()
        fake.handler = { FakeResponse(400, """{"error":"invalid_grant"}""") }
        val e = assertFailsWith<DriveAuthException> { source.accessToken() }
        assertEquals(DriveFailure.SIGN_IN_AGAIN, e.failure)
        assertEquals(DriveFailure.SIGN_IN_AGAIN, source.lastFailure)
    }

    @Test
    fun lastFailureIsClearedAfterSuccess() {
        val source = source()
        fake.handler = { FakeResponse(429, """{"error":"rate_limited"}""") }
        assertFailsWith<DriveAuthException> { source.accessToken() }
        assertEquals(DriveFailure.RATE_LIMITED, source.lastFailure)

        fake.handler = { FakeResponse(200, """{"access_token":"at-ok","expires_in":3600}""") }
        assertEquals("at-ok", source.accessToken())
        assertNull(source.lastFailure)
    }

    @Test
    fun aReplacedRefreshTokenIsUsedOnTheNextRefresh() {
        val source = source("rt-old-revoked")
        assertEquals("at-1", source.accessToken())
        DriveTokenSource.replaceRefreshToken("rt-old-revoked", "rt-new")
        // The cached access token was issued for the revoked grant: it is dropped and the new refresh token is used.
        assertEquals("at-2", source.accessToken())
        val last = fake.requests.last { it.path == "/drive/refresh" }
        kotlin.test.assertTrue(last.body.contains("rt-new"))
        kotlin.test.assertFalse(last.body.contains("rt-old-revoked"))
    }
}
