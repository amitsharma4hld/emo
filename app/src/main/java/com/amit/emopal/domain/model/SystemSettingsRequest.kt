package com.amit.emopal.domain.model

/** A one-time deep link to a system Settings screen, or a runtime-permission dialog, the app needs
 *  the user to answer — distinct from [Reaction], which is a face animation, not a system-level
 *  ask. The runtime ones are asked the first time a tool needs them, never at launch. */
enum class SystemSettingsRequest {
    NOTIFICATION_ACCESS,
    /** Contacts (to resolve a name) and Call Phone (to dial without a tap) — asked together. */
    PHONE_PERMISSIONS,
    CALENDAR_PERMISSIONS
}
