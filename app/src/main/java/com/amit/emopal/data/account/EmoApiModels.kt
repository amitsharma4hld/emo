package com.amit.emopal.data.account

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Mirrors the backend's `/v1/me` response (camelCase JSON). */
@Serializable
data class Me(
    val user: MeUser,
    val plan: String,
    val planSource: String,
    val planExpiresAt: String? = null,
    val limits: JsonObject = JsonObject(emptyMap()),
    val banned: Boolean = false,
)

@Serializable
data class MeUser(
    val uid: String,
    val email: String? = null,
    val displayName: String? = null,
    val preferredName: String? = null,
    val addressForm: String? = null,
    val language: String? = null,
    val state: String? = null,
    val city: String? = null,
)

@Serializable
data class SyncRecord(
    val kind: String,
    val id: String,
    val payload: JsonObject,
    val updatedAt: String,
    val deleted: Boolean,
)

@Serializable
data class PushResult(val accepted: List<String>, val rejected: List<SyncRecord> = emptyList())

@Serializable
data class PullResult(
    val records: List<SyncRecord>,
    val serverTime: String,
    val more: Boolean,
    val nextSince: String? = null,
)

/** Null fields are omitted from the request body. */
@Serializable
data class ProfilePatch(
    val preferredName: String? = null,
    val addressForm: String? = null,
    val language: String? = null,
)

@Serializable internal data class RegionBody(val state: String, val city: String)
@Serializable internal data class DeviceBody(val fcmToken: String, val appVersion: String)
@Serializable internal data class VerifyBody(val purchaseToken: String)
@Serializable internal data class PushBody(val records: List<SyncRecord>)
@Serializable internal data class ProblemBody(val code: String? = null)

sealed interface ApiResult<out T> {
    data class Ok<T>(val value: T) : ApiResult<T>
    data object Suspended : ApiResult<Nothing>
    data object NotFound : ApiResult<Nothing>
    data object Unauthorized : ApiResult<Nothing>
    /** [cause] is the backend `code` when present (e.g. PURCHASE_OWNED_BY_ANOTHER_ACCOUNT), else a short reason. */
    data class Unavailable(val cause: String) : ApiResult<Nothing>
}
