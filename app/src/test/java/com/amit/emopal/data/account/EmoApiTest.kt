package com.amit.emopal.data.account

import android.app.Activity
import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.account.Me
import com.amit.emopal.domain.account.SyncRecord
import com.amit.emopal.domain.account.MeUser
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.domain.ports.SignInResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EmoApiTest {
    private class FakeAuth(var token: String? = "t1", var refreshed: String? = "t2") : AuthSession {
        override val uid: StateFlow<String?> = MutableStateFlow("u1")
        override val configured = true
        var refreshCalls = 0
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled
        override suspend fun idToken(forceRefresh: Boolean): String? {
            if (!forceRefresh) return token
            refreshCalls++
            return refreshed
        }
        override suspend fun signOut() {}
    }

    private lateinit var server: MockWebServer
    private lateinit var auth: FakeAuth
    private lateinit var api: EmoApi

    private val meJson = """{"user":{"uid":"u1","email":"a@b.c","displayName":null,"preferredName":"Amit","addressForm":"masculine","language":"hinglish","state":null,"city":null},"plan":"free","planSource":"default","planExpiresAt":null,"limits":{"dailyMinutes":30},"banned":false,"extra":1}"""

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
        auth = FakeAuth()
        api = EmoApi(server.url("/").toString().trimEnd('/') + "/", OkHttpClient(), auth)
    }

    @After fun tearDown() = server.shutdown()

    private fun problem(status: Int, code: String) = MockResponse().setResponseCode(status)
        .setHeader("Content-Type", "application/problem+json")
        .setBody("""{"type":"about:blank","title":"x","status":$status,"code":"$code"}""")

    @Test fun sendsBearerTokenAndParsesMe() = runBlocking {
        server.enqueue(MockResponse().setBody(meJson))
        val r = api.signIn()
        assertTrue(r is ApiResult.Ok)
        assertEquals("Amit", (r as ApiResult.Ok).value.user.preferredName)
        val req = server.takeRequest()
        assertEquals("Bearer t1", req.getHeader("Authorization"))
        assertEquals("POST", req.method)
        assertEquals("/v1/me", req.path)
    }

    @Test fun unauthorizedThenOkRefreshesOnce() = runBlocking {
        server.enqueue(problem(401, "INVALID_TOKEN"))
        server.enqueue(MockResponse().setBody(meJson))
        val r = api.signIn()
        assertTrue(r is ApiResult.Ok)
        assertEquals(1, auth.refreshCalls)
        server.takeRequest()
        assertEquals("Bearer t2", server.takeRequest().getHeader("Authorization"))
    }

    @Test fun unauthorizedTwiceIsUnauthorized() = runBlocking {
        server.enqueue(problem(401, "INVALID_TOKEN"))
        server.enqueue(problem(401, "INVALID_TOKEN"))
        assertEquals(ApiResult.Unauthorized, api.signIn())
        assertEquals(1, auth.refreshCalls)
        assertEquals(2, server.requestCount)
    }

    @Test fun noTokenIsUnauthorizedWithoutRequest() = runBlocking {
        auth.token = null
        assertEquals(ApiResult.Unauthorized, api.signIn())
        assertEquals(0, server.requestCount)
    }

    @Test fun blankBaseUrlIsNotConfigured() = runBlocking {
        val r = EmoApi("", OkHttpClient(), auth).signIn()
        assertEquals(ApiResult.Unavailable("not configured"), r)
    }

    @Test fun suspendedAndNotFound() = runBlocking {
        server.enqueue(problem(403, "ACCOUNT_SUSPENDED"))
        server.enqueue(problem(404, "ACCOUNT_NOT_FOUND"))
        assertEquals(ApiResult.Suspended, api.signIn())
        assertEquals(ApiResult.NotFound, api.updateProfile(ProfilePatch(language = "english")))
    }

    @Test fun authUnavailableCarriesCode() = runBlocking {
        server.enqueue(problem(503, "AUTH_UNAVAILABLE"))
        assertEquals(ApiResult.Unavailable("AUTH_UNAVAILABLE"), api.signIn())
    }

    @Test fun conflictCarriesCode() = runBlocking {
        server.enqueue(problem(409, "PURCHASE_OWNED_BY_ANOTHER_ACCOUNT"))
        assertEquals(ApiResult.Unavailable("PURCHASE_OWNED_BY_ANOTHER_ACCOUNT"), api.verifyPurchase("tok"))
        val req = server.takeRequest()
        assertEquals("""{"purchaseToken":"tok"}""", req.body.readUtf8())
        assertEquals("/v1/subscriptions/verify", req.path)
    }

    @Test fun serverErrorWithoutBodyIsUnavailable() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(502))
        assertTrue(api.signIn() is ApiResult.Unavailable)
    }

    @Test fun networkFailureIsUnavailable() = runBlocking {
        server.shutdown()
        assertTrue(api.signIn() is ApiResult.Unavailable)
    }

    @Test fun profilePatchOmitsNulls() = runBlocking {
        server.enqueue(MockResponse().setBody(meJson))
        api.updateProfile(ProfilePatch(language = "hinglish"))
        val req = server.takeRequest()
        assertEquals("PATCH", req.method)
        assertEquals("""{"language":"hinglish"}""", req.body.readUtf8())
    }

    @Test fun regionDeviceDeleteAre204() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(204)) }
        assertEquals(ApiResult.Ok(Unit), api.putRegion("Karnataka", "Bengaluru"))
        assertEquals(ApiResult.Ok(Unit), api.putDevice("fcm", "1.0"))
        assertEquals(ApiResult.Ok(Unit), api.deleteAccount())
        val a = server.takeRequest(); val b = server.takeRequest(); val c = server.takeRequest()
        assertEquals("PUT /v1/me/region", "${a.method} ${a.path}")
        assertEquals("""{"state":"Karnataka","city":"Bengaluru"}""", a.body.readUtf8())
        assertEquals("PUT /v1/me/device", "${b.method} ${b.path}")
        assertEquals("""{"fcmToken":"fcm","appVersion":"1.0"}""", b.body.readUtf8())
        assertEquals("DELETE /v1/me", "${c.method} ${c.path}")
    }

    @Test fun syncPushAndPull() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"accepted":["id1"],"rejected":[]}"""))
        val rec = SyncRecord("pet", "id1", buildJsonObject { put("name", "Bruno") }, "2026-12-10T10:00:00.000Z", false)
        val push = api.syncPush(listOf(rec)) as ApiResult.Ok
        assertEquals(listOf("id1"), push.value.accepted)
        val req = server.takeRequest()
        assertEquals("/v1/sync/push", req.path)
        assertTrue(req.body.readUtf8().contains(""""records":[{"kind":"pet","id":"id1","payload":{"name":"Bruno"},"updatedAt":"2026-12-10T10:00:00.000Z","deleted":false}]"""))

        server.enqueue(MockResponse().setBody("""{"records":[],"serverTime":"2026-12-10T10:00:01.000Z","more":false,"nextSince":null}"""))
        val pull = api.syncPull(null) as ApiResult.Ok
        assertFalse(pull.value.more)
        assertNull(pull.value.nextSince)
        assertEquals("/v1/sync/pull", server.takeRequest().path)
    }

    @Test fun syncPullEncodesSince() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"records":[],"serverTime":"s","more":false,"nextSince":null}"""))
        api.syncPull("2026-12-10T10:00:00.000123+05:30")
        assertEquals("/v1/sync/pull?since=2026-12-10T10%3A00%3A00.000123%2B05%3A30", server.takeRequest().path)
    }

    @Test fun a_cancelled_call_returns_promptly_instead_of_waiting_for_the_server() = runBlocking {
        server.enqueue(MockResponse().setBody(meJson).setHeadersDelay(2, java.util.concurrent.TimeUnit.SECONDS))
        val started = System.currentTimeMillis()
        val r = kotlinx.coroutines.withTimeoutOrNull(300) { api.signIn() }
        assertNull(r)
        assertTrue("took ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 1_500)
    }

    @Test fun aBadRequestCarriesTheRecordIdAndIssuePaths() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setHeader("Content-Type", "application/problem+json")
            .setBody("""{"status":400,"code":"CLOCK_SKEW","detail":"x","id":"rec-1"}"""))
        assertEquals(ApiResult.Unavailable("CLOCK_SKEW", ApiResult.BadRequest(id = "rec-1")), api.syncPush(emptyList()))
        server.enqueue(MockResponse().setResponseCode(400).setHeader("Content-Type", "application/problem+json")
            .setBody("""{"status":400,"code":"VALIDATION_FAILED","issues":[{"path":"records.3.payload.name","message":"too long"}]}"""))
        assertEquals(
            ApiResult.Unavailable("VALIDATION_FAILED", ApiResult.BadRequest(issuePaths = listOf("records.3.payload.name"))),
            api.syncPush(emptyList()),
        )
    }
}
