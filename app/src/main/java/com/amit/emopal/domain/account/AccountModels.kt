package com.amit.emopal.domain.account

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

sealed interface ApiResult<out T> {
    data class Ok<T>(val value: T) : ApiResult<T>
    data object Suspended : ApiResult<Nothing>
    data object NotFound : ApiResult<Nothing>
    data object Unauthorized : ApiResult<Nothing>
    /** [cause] is the backend `code` when present (e.g. PURCHASE_OWNED_BY_ANOTHER_ACCOUNT), else a short reason. */
    data class Unavailable(val cause: String) : ApiResult<Nothing>
}

/** One synced row on the wire; `payload` is `{}` for a tombstone. `updatedAt` is ISO-8601. */
@Serializable
data class SyncRecord(
    val kind: String,
    val id: String,
    val payload: JsonObject,
    val updatedAt: String,
    val deleted: Boolean,
)
