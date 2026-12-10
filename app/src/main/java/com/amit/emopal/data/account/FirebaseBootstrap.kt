package com.amit.emopal.data.account

import com.google.firebase.FirebaseOptions

/** Builds FirebaseOptions from BuildConfig values (no google-services.json). Pure, JVM-testable. */
object FirebaseBootstrap {
    /** Null when any value is blank: the app builds and runs, accounts just aren't configured. */
    fun options(appId: String, apiKey: String, projectId: String): FirebaseOptions? {
        if (appId.isBlank() || apiKey.isBlank() || projectId.isBlank()) return null
        return FirebaseOptions.Builder()
            .setApplicationId(appId.trim())
            .setApiKey(apiKey.trim())
            .setProjectId(projectId.trim())
            .build()
    }
}
