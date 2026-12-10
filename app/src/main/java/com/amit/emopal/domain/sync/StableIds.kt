package com.amit.emopal.domain.sync

import java.security.MessageDigest

/** Deterministic UUIDs so the same row gets the same id on every phone (RFC 4122 §4.3, version 5). */
object StableIds {
    /** Fixed, randomly generated namespace for EMO sync ids. NEVER change it: ids would all change. */
    const val NAMESPACE = "981bc9ee-1358-436e-87ae-bdeceffdaf26"

    fun uuidFor(kind: String, naturalKey: String): String = uuid5(NAMESPACE, "$kind:$naturalKey")

    fun personKey(name: String): String = name.trim().lowercase()
    fun memoryFactKey(personName: String, category: String, fact: String, createdAt: Long): String =
        "${personKey(personName)}|$category|$fact|$createdAt"
    fun achievementKey(name: String): String = "achievement:$name"
    const val RELATIONSHIP_STATS_KEY = "stats"

    private val UUID_SHAPE = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    /** A cabin member whose id already is a UUID keeps it; legacy numeric ids are derived. */
    fun cabinMemberUuid(id: String): String =
        if (UUID_SHAPE.matches(id)) id.lowercase() else uuidFor("cabin_member", id)

    fun uuid5(namespace: String, name: String): String {
        val nsHex = namespace.replace("-", "")
        val ns = ByteArray(16) { nsHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val h = MessageDigest.getInstance("SHA-1").digest(ns + name.toByteArray(Charsets.UTF_8))
        val b = h.copyOf(16)
        b[6] = ((b[6].toInt() and 0x0f) or 0x50).toByte()
        b[8] = ((b[8].toInt() and 0x3f) or 0x80).toByte()
        val hex = b.joinToString("") { String.format(java.util.Locale.ROOT, "%02x", it) }
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20)}"
    }
}
