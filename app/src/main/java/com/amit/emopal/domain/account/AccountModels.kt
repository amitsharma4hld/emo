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
    /**
     * [cause] is the backend `code` when present (e.g. PURCHASE_OWNED_BY_ANOTHER_ACCOUNT), else a short reason.
     * [badRequest] is set for a 400: the server refused this request as sent, so repeating it won't help.
     */
    data class Unavailable(val cause: String, val badRequest: BadRequest? = null) : ApiResult<Nothing>

    /** A 400's details: the record `id` (CLOCK_SKEW) and the failing field paths (VALIDATION_FAILED, e.g. `records.3.payload.name`). */
    data class BadRequest(val id: String? = null, val issuePaths: List<String> = emptyList())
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
