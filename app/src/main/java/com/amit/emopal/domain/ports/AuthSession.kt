package com.amit.emopal.domain.ports

import android.app.Activity
import kotlinx.coroutines.flow.StateFlow

sealed interface SignInResult {
    data class Success(val uid: String) : SignInResult
    data object Cancelled : SignInResult
    data class Failed(val reason: String) : SignInResult
    data object NotConfigured : SignInResult
}

/** The signed-in Firebase user. Every method is safe to call when accounts aren't configured. */
interface AuthSession {
    /** Current Firebase uid, or null when signed out / not configured. */
    val uid: StateFlow<String?>
    val configured: Boolean
    suspend fun signInWithGoogle(activity: Activity): SignInResult
    /** A Firebase ID token for Authorization headers (never log it); null when signed out or on failure. */
    suspend fun idToken(forceRefresh: Boolean = false): String?
    suspend fun signOut()
}
