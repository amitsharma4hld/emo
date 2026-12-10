package com.amit.emopal.presentation.account

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amit.emopal.BuildConfig
import com.amit.emopal.data.account.AccountRepository
import com.amit.emopal.data.sync.SyncRepository
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.LanguageChoice
import com.amit.emopal.domain.ports.SignInResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class AccountViewModel @Inject constructor(
    private val repository: AccountRepository,
    private val sync: SyncRepository,
) : ViewModel() {
    val state: StateFlow<AccountState> = repository.state

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    val needsLanguageChoice: StateFlow<Boolean> = repository.needsLanguageChoice

    fun chooseLanguage(choice: LanguageChoice) {
        viewModelScope.launch { repository.setLanguage(choice) }
    }

    /** "Restore your EMO from your account?" is waiting for an answer. */
    val restorePrompt: StateFlow<Boolean> = sync.restorePrompt
    fun answerRestore(restore: Boolean) = sync.answerRestore(restore)

    val debugBypassAvailable: Boolean = BuildConfig.DEBUG

    fun signIn(activity: Activity) {
        if (_busy.value) return
        _busy.value = true
        _error.value = null
        viewModelScope.launch {
            val result = repository.signIn(activity)
            _busy.value = false
            _error.value = when (result) {
                is SignInResult.Failed -> "Couldn't sign in. Check your connection and try again."
                else -> null // Success moves the state on its own; Cancelled is silent
            }
        }
    }

    /** From the suspended screen: nothing can sync, so sign out and wipe this phone's copy. */
    fun signOut() {
        viewModelScope.launch(Dispatchers.IO) { sync.signOutAnyway() }
    }

    fun continueWithoutAccount() = repository.continueWithoutAccount()
}
