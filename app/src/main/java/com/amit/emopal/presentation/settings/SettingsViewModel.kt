package com.amit.emopal.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amit.emopal.data.account.AccountRepository
import com.amit.emopal.data.billing.DebugPlanOverride
import com.amit.emopal.data.sync.SignOutResult
import com.amit.emopal.data.sync.SyncRepository
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.model.ConversationLanguage
import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.ports.CabinMemberRepository
import com.amit.emopal.domain.ports.ProactiveStateStore
import com.amit.emopal.domain.service.PersonaController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * This app's first settings screen — thin on purpose. Nothing here is live/observed from
 * elsewhere while the screen is open, so a plain read-on-open, write-on-change passthrough over
 * [ProactiveStateStore] is enough; no StateFlow needed. The one exception is the drive persona,
 * which *can* change underneath this screen (by voice, mid-drive), so it's observed.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val proactiveState: ProactiveStateStore,
    private val personaController: PersonaController,
    private val cabinMembers: CabinMemberRepository,
    private val debugPlanOverride: DebugPlanOverride,
    private val accountRepository: AccountRepository,
    private val sync: SyncRepository,
) : ViewModel() {

    fun autoLaunchEnabled(): Boolean = proactiveState.autoLaunchEnabled()
    fun setAutoLaunchEnabled(enabled: Boolean) = proactiveState.setAutoLaunchEnabled(enabled)

    fun autoLaunchDelaySeconds(): Int = proactiveState.autoLaunchDelaySeconds()
    fun setAutoLaunchDelaySeconds(seconds: Int) = proactiveState.setAutoLaunchDelaySeconds(seconds)

    val persona: StateFlow<DrivePersona> = personaController.persona
    fun setPersona(persona: DrivePersona) = personaController.set(persona)

    /** Not voice-settable like persona, and not read mid-session — a plain getter/setter over
     *  [ProactiveStateStore] is enough, same as [autoLaunchEnabled]. */
    fun conversationLanguage(): ConversationLanguage = proactiveState.conversationLanguage()
    fun setConversationLanguage(language: ConversationLanguage) {
        proactiveState.setConversationLanguage(language)
        viewModelScope.launch { accountRepository.syncLanguageFromSettings(language) }
    }

    /** Read fresh on every tool call, so a plain getter/setter is enough — see
     *  [com.amit.emopal.domain.model.ScreenCard]. */
    fun screenCardsEnabled(): Boolean = proactiveState.screenCardsEnabled()
    fun setScreenCardsEnabled(enabled: Boolean) = proactiveState.setScreenCardsEnabled(enabled)

    /** Off by default — live, not a plain getter, since turning it on should start matching
     *  immediately rather than waiting for this screen to be reopened. See
     *  [com.amit.emopal.presentation.home.HomeViewModel.watchCabinMemberRecognition]. */
    val recognitionEnabled: StateFlow<Boolean> =
        cabinMembers.observeRecognitionEnabled().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val memberCount: StateFlow<Int> = cabinMembers.observeAll()
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun setRecognitionEnabled(enabled: Boolean) = viewModelScope.launch {
        cabinMembers.setRecognitionEnabled(enabled)
    }

    /** The signed-in email for the Account section ("" if the account has none); null when not signed in (DebugBypass). */
    val accountEmail: StateFlow<String?> = accountRepository.state
        .map(::emailOf)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emailOf(accountRepository.state.value))

    private fun emailOf(state: AccountState): String? = (state as? AccountState.Active)?.let { it.me.user.email.orEmpty() }

    private val _accountBusy = MutableStateFlow(false)
    /** A final sync or the delete call is running. */
    val accountBusy: StateFlow<Boolean> = _accountBusy.asStateFlow()

    private val _signOutNeedsConfirmation = MutableStateFlow(false)
    val signOutNeedsConfirmation: StateFlow<Boolean> = _signOutNeedsConfirmation.asStateFlow()

    private val _accountError = MutableStateFlow<String?>(null)
    val accountError: StateFlow<String?> = _accountError.asStateFlow()

    /** Final sync, then sign out and wipe; if the sync fails the driver is asked first. Also "Connect and try again". */
    fun signOut() = runAccountAction {
        _signOutNeedsConfirmation.value = false
        if (sync.signOut() == SignOutResult.NeedsConfirmation) _signOutNeedsConfirmation.value = true
    }

    fun signOutAnyway() = runAccountAction {
        _signOutNeedsConfirmation.value = false
        sync.signOutAnyway()
    }

    fun dismissSignOut() { _signOutNeedsConfirmation.value = false }

    fun deleteAccount() = runAccountAction {
        if (!sync.deleteAccount()) _accountError.value = "Couldn't delete your account. Check your connection and try again."
    }

    fun dismissAccountError() { _accountError.value = null }

    private fun runAccountAction(block: suspend () -> Unit) {
        if (_accountBusy.value) return
        _accountBusy.value = true
        _accountError.value = null
        viewModelScope.launch(Dispatchers.IO) { // sync diffs every row: off the main thread
            try { block() } finally { _accountBusy.value = false }
        }
    }

    /** Debug builds only: forces a plan regardless of Play. `null` = no override. */
    val planOverride: StateFlow<Plan?> = debugPlanOverride.override
    fun setPlanOverride(plan: Plan?) = debugPlanOverride.set(plan)
}
