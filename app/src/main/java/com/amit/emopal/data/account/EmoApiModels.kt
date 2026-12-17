package com.amit.emopal.data.account

import com.amit.emopal.domain.account.SyncRecord
import kotlinx.serialization.Serializable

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
@Serializable internal data class ForgetDeviceBody(val fcmToken: String)
@Serializable internal data class VerifyBody(val purchaseToken: String)
@Serializable internal data class PushBody(val records: List<SyncRecord>)
@Serializable internal data class ProblemBody(
    val code: String? = null,
    /** CLOCK_SKEW names the offending record. */
    val id: String? = null,
    /** VALIDATION_FAILED: one entry per failing field, `path` like `records.3.payload.name`. */
    val issues: List<ProblemIssue> = emptyList(),
)
@Serializable internal data class ProblemIssue(val path: String = "")
