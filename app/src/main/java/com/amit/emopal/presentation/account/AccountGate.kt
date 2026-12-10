package com.amit.emopal.presentation.account

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import com.amit.emopal.domain.account.AccountState

/** Shows [content] only for an allowed account; otherwise the sign-in / checking / suspended screen. */
@Composable
fun AccountGate(content: @Composable () -> Unit) {
    val vm: AccountViewModel = hiltViewModel()
    val state by vm.state.collectAsState()
    val busy by vm.busy.collectAsState()
    val error by vm.error.collectAsState()
    val activity = LocalContext.current as Activity
    when (state) {
        is AccountState.Active, AccountState.DebugBypass -> {
            content()
            val needsLanguage by vm.needsLanguageChoice.collectAsState()
            val restorePrompt by vm.restorePrompt.collectAsState()
            if (restorePrompt) {
                RestoreDialog(onRestore = { vm.answerRestore(true) }, onKeepLocal = { vm.answerRestore(false) })
            } else if (needsLanguage) {
                LanguagePickerDialog(onChoose = vm::chooseLanguage)
            }
        }
        AccountState.Checking -> CheckingScreen()
        AccountState.Suspended -> {
            var confirm by remember { mutableStateOf(false) }
            SuspendedScreen(onSignOut = { confirm = true })
            if (confirm) SuspendedSignOutDialog(onSignOutAnyway = { confirm = false; vm.signOut() }, onCancel = { confirm = false })
        }
        AccountState.SignedOut, AccountState.NotConfigured -> SignInScreen(
            configured = state != AccountState.NotConfigured,
            busy = busy,
            error = error,
            onSignIn = { vm.signIn(activity) },
            debugBypass = if (vm.debugBypassAvailable && state == AccountState.NotConfigured) vm::continueWithoutAccount else null,
        )
    }
}
