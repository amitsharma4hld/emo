package com.amit.emopal.data.account

import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.account.Me
import com.amit.emopal.domain.account.SyncRecord
import com.amit.emopal.data.sync.SyncBackend
import com.amit.emopal.domain.ports.AuthSession
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/** The EMO backend client. Tokens go only in the Authorization header and are never logged. */
class EmoApi(baseUrl: String, http: OkHttpClient, private val auth: AuthSession) : AccountBackend, SyncBackend {
    private val base = baseUrl.trim().trimEnd('/')
    private val http = http.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    override suspend fun signIn(): ApiResult<Me> = call("POST", "/v1/me", null, Me.serializer())

    override suspend fun updateProfile(patch: ProfilePatch): ApiResult<Me> =
        call("PATCH", "/v1/me", json.encodeToString(ProfilePatch.serializer(), patch), Me.serializer())

    suspend fun putRegion(state: String, city: String): ApiResult<Unit> =
        call("PUT", "/v1/me/region", json.encodeToString(RegionBody.serializer(), RegionBody(state, city)), null)

    suspend fun putDevice(fcmToken: String, appVersion: String): ApiResult<Unit> =
        call("PUT", "/v1/me/device", json.encodeToString(DeviceBody.serializer(), DeviceBody(fcmToken, appVersion)), null)

    /** Sign-out: the server stops sending this account's pushes to [fcmToken]. */
    suspend fun forgetDevice(fcmToken: String): ApiResult<Unit> =
        call("DELETE", "/v1/me/device", json.encodeToString(ForgetDeviceBody.serializer(), ForgetDeviceBody(fcmToken)), null)

    override suspend fun deleteAccount(): ApiResult<Unit> = call("DELETE", "/v1/me", null, null)

    override suspend fun verifyPurchase(token: String): ApiResult<Me> =
        call("POST", "/v1/subscriptions/verify", json.encodeToString(VerifyBody.serializer(), VerifyBody(token)), Me.serializer())

    override suspend fun syncPush(records: List<SyncRecord>): ApiResult<PushResult> =
        call("POST", "/v1/sync/push", json.encodeToString(PushBody.serializer(), PushBody(records)), PushResult.serializer())

    override suspend fun syncPull(since: String?): ApiResult<PullResult> =
        call("GET", "/v1/sync/pull", null, PullResult.serializer(), query = since?.let { "since" to it })

    /** [ok] null means the success response has no body (204) and the result is Unit. */
    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> call(
        method: String,
        path: String,
        body: String?,
        ok: KSerializer<T>?,
        query: Pair<String, String>? = null,
    ): ApiResult<T> {
        if (base.isEmpty()) return ApiResult.Unavailable("not configured")
        val url = (base + path).toHttpUrlOrNull()?.newBuilder()
            ?.apply { query?.let { addQueryParameter(it.first, it.second) } }
            ?.build() ?: return ApiResult.Unavailable("not configured")
        var token = auth.idToken() ?: run {
            android.util.Log.w(TAG, "$method $path: no ID token")
            return ApiResult.Unauthorized
        }
        var refreshed = false
        while (true) {
            val outcome = try {
                execute(method, url, body, token)
            } catch (e: IOException) {
                android.util.Log.w(TAG, "$method $path failed: ${e.javaClass.simpleName}: ${e.message}")
                return ApiResult.Unavailable(e.javaClass.simpleName)
            }
            val (status, text) = outcome
            android.util.Log.i(TAG, "$method $path -> $status")
            if (status in 200..299) {
                if (ok == null) return ApiResult.Ok(Unit) as ApiResult<T>
                return try {
                    ApiResult.Ok(json.decodeFromString(ok, text))
                } catch (e: Exception) {
                    ApiResult.Unavailable("bad response")
                }
            }
            val problem = problem(text)
            val code = problem?.code
            when {
                status == 401 -> {
                    if (refreshed) return ApiResult.Unauthorized
                    refreshed = true
                    token = auth.idToken(forceRefresh = true) ?: return ApiResult.Unauthorized
                }
                status == 403 && code == "ACCOUNT_SUSPENDED" -> return ApiResult.Suspended
                status == 404 && code == "ACCOUNT_NOT_FOUND" -> return ApiResult.NotFound
                status == 400 -> return ApiResult.Unavailable(
                    code ?: "HTTP 400",
                    ApiResult.BadRequest(problem?.id, problem?.issues.orEmpty().map { it.path }),
                )
                else -> return ApiResult.Unavailable(code ?: "HTTP $status")
            }
        }
    }

    /** Async OkHttp call: cancelling the coroutine cancels the HTTP call (so a timeout really bounds it). */
    private suspend fun execute(method: String, url: okhttp3.HttpUrl, body: String?, token: String): Pair<Int, String> {
        val requestBody: RequestBody? = when {
            body != null -> body.toRequestBody(JSON_TYPE)
            method == "GET" || method == "DELETE" -> null
            else -> ByteArray(0).toRequestBody(null)
        }
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .method(method, requestBody)
            .build()
        return suspendCancellableCoroutine { cont ->
            val call = http.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use { it.code to (it.body?.string().orEmpty()) }
                    } catch (e: Exception) {
                        // Anything thrown here must still resume the caller; it maps to Unavailable there.
                        cont.resumeWithException(e as? IOException ?: IOException("bad response", e))
                        return
                    }
                    cont.resume(result)
                }
            })
        }
    }

    private fun problem(text: String): ProblemBody? = try {
        json.decodeFromString(ProblemBody.serializer(), text)
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val TAG = "EmoApi"
        val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        val json = Json { explicitNulls = false; ignoreUnknownKeys = true }
    }
}
