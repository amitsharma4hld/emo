package com.amit.emopal.data.account

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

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
