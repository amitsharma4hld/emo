package com.amit.emopal.data.account

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.amit.emopal.BuildConfig
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.domain.ports.SignInResult
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FirebaseAuthSession @Inject constructor(
    @ApplicationContext private val context: Context,
) : AuthSession {

    // Resolved lazily: FirebaseAuth only exists once FirebaseApp has been initialised (EmoPalApp does
    // that before Hilt injects), and a missing config must never crash. The auth-state listener that
    // feeds `uid` is attached the first time auth becomes available.
    private var attachedAuth: FirebaseAuth? = null

    @Synchronized
    private fun auth(): FirebaseAuth? {
        attachedAuth?.let { return it }
        val resolved = runCatching {
            if (FirebaseApp.getApps(context).isEmpty()) {
                Log.w(TAG, "No FirebaseApp: accounts not configured in this build")
                null
            } else {
                FirebaseAuth.getInstance()
            }
        }.onFailure { Log.w(TAG, "FirebaseAuth unavailable: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull() ?: return null
        _uid.value = resolved.currentUser?.uid
        resolved.addAuthStateListener { _uid.value = it.currentUser?.uid }
        attachedAuth = resolved
        return resolved
    }

    private val _uid = MutableStateFlow<String?>(null)
    override val uid: StateFlow<String?>
        get() {
            auth()
            return _uid.asStateFlow()
        }

    override val configured: Boolean
        get() = BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank() && auth() != null

    override suspend fun signInWithGoogle(activity: Activity): SignInResult {
        val firebaseAuth = auth()
        if (!configured || firebaseAuth == null) return SignInResult.NotConfigured
        return try {
            val option = GetGoogleIdOption.Builder()
                .setServerClientId(BuildConfig.GOOGLE_WEB_CLIENT_ID)
                .setFilterByAuthorizedAccounts(false)
                .build()
            val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
            val credential = CredentialManager.create(activity).getCredential(activity, request).credential
            if (credential !is CustomCredential ||
                credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                return SignInResult.Failed("Unexpected credential type")
            }
            val googleIdToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
            val result = firebaseAuth.signInWithCredential(GoogleAuthProvider.getCredential(googleIdToken, null)).await()
            val uid = result.user?.uid ?: return SignInResult.Failed("No user returned")
            _uid.value = uid
            SignInResult.Success(uid)
        } catch (e: GetCredentialCancellationException) {
            SignInResult.Cancelled
        } catch (e: CancellationException) {
            throw e
        } catch (e: GetCredentialException) {
            Log.w(TAG, "Credential Manager sign-in failed: ${e.javaClass.simpleName}")
            SignInResult.Failed(e.message ?: e.javaClass.simpleName)
        } catch (e: Exception) {
            Log.w(TAG, "Firebase sign-in failed: ${e.javaClass.simpleName}")
            SignInResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    override suspend fun idToken(forceRefresh: Boolean): String? {
        val user = auth()?.currentUser ?: return null
        return try {
            user.getIdToken(forceRefresh).await().token
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "ID token fetch failed: ${e.javaClass.simpleName}")
            null
        }
    }

    override suspend fun signOut() {
        val firebaseAuth = auth() ?: return
        firebaseAuth.signOut()
        _uid.value = null
        try {
            CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "clearCredentialState failed: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "FirebaseAuthSession"
    }
}
