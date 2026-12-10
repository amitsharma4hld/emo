package com.amit.emopal.data.ai

import android.content.ContextWrapper
import com.amit.emopal.domain.ports.ProxyAuth
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class GeminiClientProxyAuthTest {

    private class FakeAuth(
        var token: String? = "tok-1",
        var refreshed: String? = "tok-2",
        override val allowKeyOnly: Boolean = false
    ) : ProxyAuth {
        val asked = mutableListOf<Boolean>()
        var suspended = 0
        var suspected = 0
        var confirms = true
        override suspend fun bearer(forceRefresh: Boolean): String? {
            asked += forceRefresh
            return if (forceRefresh) refreshed else token
        }
        override fun onSuspended() { suspended++ }
        override suspend fun confirmSuspended(): Boolean { suspected++; return confirms }
    }

    private lateinit var server: MockWebServer
    private val ok = """{"candidates":[{"content":{"parts":[{"text":"hi"}]}}]}"""

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { server.shutdown() }

    private fun client(auth: FakeAuth): GeminiClient {
        val base = server.url("/").toString().trimEnd('/')
        return GeminiClient(ContextWrapper(null), auth).also {
            it.backendOverride = GeminiBackend.VertexProxy(base, "app-key")
            it.identityOverride = "com.amit.emopal" to null
        }
    }

    private suspend fun GeminiClient.ask() = generate("hello", policy = GeminiCallPolicy(callTimeoutMs = 5_000, totalTimeoutMs = 10_000, busyRetryRounds = 0))

    @Test
    fun `generateContent sends the app key and the bearer token`() = runBlocking {
        server.enqueue(MockResponse().setBody(ok))
        assertEquals("hi", client(FakeAuth()).ask())
        val req = server.takeRequest()
        assertEquals("app-key", req.getHeader("x-emo-key"))
        assertEquals("Bearer tok-1", req.getHeader("Authorization"))
    }

    @Test
    fun `a 401 refreshes the token once and retries`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401,"status":"UNAUTHENTICATED","message":"Sign in required"}}"""))
        server.enqueue(MockResponse().setBody(ok))
        val auth = FakeAuth()
        assertEquals("hi", client(auth).ask())
        assertEquals("Bearer tok-1", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer tok-2", server.takeRequest().getHeader("Authorization"))
        assertEquals(listOf(false, true), auth.asked)
    }

    @Test
    fun `a second 401 is not retried again`() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401,"status":"UNAUTHENTICATED","message":"x"}}""")) }
        try { client(FakeAuth()).ask(); fail() } catch (e: GeminiApiException) { assertEquals(401, e.code) }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `403 ACCOUNT_SUSPENDED reports suspension and throws`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"ACCOUNT_SUSPENDED"}"""))
        val auth = FakeAuth()
        try { client(auth).ask(); fail() } catch (e: AccountSuspendedException) { /* expected */ }
        assertEquals(1, auth.suspended)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `429 MONTHLY_LIMIT throws MonthlyLimitException without trying other models`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":"MONTHLY_LIMIT"}"""))
        try { client(FakeAuth()).ask(); fail() } catch (e: MonthlyLimitException) { /* expected */ }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `503 AUTH_UNAVAILABLE stays an ordinary API failure`() = runBlocking {
        repeat(8) { server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":"AUTH_UNAVAILABLE"}""")) }
        try { client(FakeAuth()).ask(); fail() } catch (e: GeminiBusyException) { /* network-failure path */ }
    }

    @Test
    fun `signed out sends nothing and throws NotSignedIn`() = runBlocking {
        try { client(FakeAuth(token = null)).ask(); fail() } catch (e: NotSignedInException) { /* expected */ }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `debug bypass without a token sends the key only`() = runBlocking {
        server.enqueue(MockResponse().setBody(ok))
        client(FakeAuth(token = null, allowKeyOnly = true)).ask()
        val req = server.takeRequest()
        assertEquals("app-key", req.getHeader("x-emo-key"))
        assertNull(req.getHeader("Authorization"))
    }

    @Test
    fun `plan-limits stays key only`() = runBlocking {
        server.enqueue(MockResponse().setBody("{}"))
        val auth = FakeAuth()
        assertEquals("{}", client(auth).fetchPlanLimits())
        val req = server.takeRequest()
        assertEquals("app-key", req.getHeader("x-emo-key"))
        assertNull(req.getHeader("Authorization"))
        assertTrue(auth.asked.isEmpty())
    }

    @Test
    fun `telemetry carries the bearer token`() = runBlocking {
        server.enqueue(MockResponse().setBody("{}"))
        assertTrue(client(FakeAuth()).postTelemetry(kotlinx.serialization.json.JsonObject(emptyMap())))
        assertEquals("Bearer tok-1", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `live headers include the bearer token`() = runBlocking {
        val c = client(FakeAuth())
        val endpoint = GeminiBackend.VertexProxy("https://proxy.example", "app-key").liveEndpoint()!!
        val headers = c.liveHeaders(endpoint, forceRefresh = false)
        assertEquals("Bearer tok-1", headers["Authorization"])
        assertEquals("app-key", headers["x-emo-key"])
        assertFalse(c.liveHeaders(endpoint, false).containsKey("x-goog-api-key"))
    }

    @Test
    fun `telemetry refreshes the token once on a 401 and retries`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setBody("{}"))
        assertTrue(client(FakeAuth()).postTelemetry(kotlinx.serialization.json.JsonObject(emptyMap())))
        assertEquals("Bearer tok-1", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer tok-2", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `a Live upgrade refused with 403 asks the account to confirm, never reports suspension itself`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403))
        val auth = FakeAuth().apply { confirms = true }
        try {
            client(auth).openLive(setupFor = { _, _ -> kotlinx.serialization.json.JsonObject(emptyMap()) })
            fail()
        } catch (e: AccountSuspendedException) { /* expected */ }
        assertEquals(1, auth.suspected)
        assertEquals(0, auth.suspended)
        assertEquals("Bearer tok-1", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `a Live upgrade refused with 429 is a monthly limit`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429))
        try {
            client(FakeAuth()).openLive(setupFor = { _, _ -> kotlinx.serialization.json.JsonObject(emptyMap()) })
            fail()
        } catch (e: MonthlyLimitException) { /* expected */ }
    }

    @Test
    fun `a Live upgrade refused with 401 refreshes the token and reconnects`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {
            override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
                webSocket.send("""{"setupComplete":{}}""")
            }
        }))
        val connection = client(FakeAuth()).openLive(setupFor = { _, _ -> kotlinx.serialization.json.JsonObject(emptyMap()) })
        connection.close()
        assertEquals("Bearer tok-1", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer tok-2", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `a Live 403 the account does not confirm is an ordinary Live failure`() = runBlocking {
        repeat(4) { server.enqueue(MockResponse().setResponseCode(403)) }
        val auth = FakeAuth().apply { confirms = false }
        try {
            client(auth).openLive(setupFor = { _, _ -> kotlinx.serialization.json.JsonObject(emptyMap()) })
            fail()
        } catch (e: GeminiLiveUnavailableException) { /* the fallback path */ }
        assertEquals(1, auth.suspected)
        assertEquals(0, auth.suspended)
    }
}
