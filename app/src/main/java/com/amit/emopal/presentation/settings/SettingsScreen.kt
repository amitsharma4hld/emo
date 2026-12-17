package com.amit.emopal.presentation.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amit.emopal.BuildConfig
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.model.ConversationLanguage
import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.presentation.account.DeleteAccountDialog
import com.amit.emopal.presentation.account.SignOutDialog

/** Route = stateful shell owning the ViewModel, same split as [com.amit.emopal.presentation.home.HomeRoute]. */
@Composable
fun SettingsRoute(
    viewModel: SettingsViewModel = hiltViewModel(),
    onBack: () -> Unit,
    onOpenMemory: () -> Unit = {},
    onOpenCabinMembers: () -> Unit = {},
    onOpenUsage: () -> Unit = {},
    onOpenPlans: () -> Unit = {}
) {
    var enabled by remember { mutableStateOf(viewModel.autoLaunchEnabled()) }
    var delaySeconds by remember { mutableStateOf(viewModel.autoLaunchDelaySeconds()) }
    var language by remember { mutableStateOf(viewModel.conversationLanguage()) }
    var screenCards by remember { mutableStateOf(viewModel.screenCardsEnabled()) }
    val persona by viewModel.persona.collectAsStateWithLifecycle()
    val recognitionEnabled by viewModel.recognitionEnabled.collectAsStateWithLifecycle()
    val memberCount by viewModel.memberCount.collectAsStateWithLifecycle()
    val planOverride by viewModel.planOverride.collectAsStateWithLifecycle()
    val accountEmail by viewModel.accountEmail.collectAsStateWithLifecycle()
    val accountBusy by viewModel.accountBusy.collectAsStateWithLifecycle()
    val signOutNeedsConfirmation by viewModel.signOutNeedsConfirmation.collectAsStateWithLifecycle()
    val accountError by viewModel.accountError.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }

    if (signOutNeedsConfirmation) {
        SignOutDialog(
            onRetry = viewModel::signOut,
            onSignOutAnyway = viewModel::signOutAnyway,
            onDismiss = viewModel::dismissSignOut,
        )
    }
    if (confirmDelete) {
        DeleteAccountDialog(
            onDelete = { confirmDelete = false; viewModel.deleteAccount() },
            onCancel = { confirmDelete = false },
        )
    }
    accountError?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::dismissAccountError,
            text = { Text(message) },
            confirmButton = { TextButton(onClick = viewModel::dismissAccountError) { Text("OK") } },
        )
    }

    SettingsScreen(
        autoLaunchEnabled = enabled,
        autoLaunchDelaySeconds = delaySeconds,
        persona = persona,
        language = language,
        screenCardsEnabled = screenCards,
        recognitionEnabled = recognitionEnabled,
        memberCount = memberCount,
        planOverride = planOverride,
        onPlanOverrideChange = viewModel::setPlanOverride,
        onAutoLaunchEnabledChange = {
            enabled = it
            viewModel.setAutoLaunchEnabled(it)
        },
        onAutoLaunchDelayChange = {
            delaySeconds = it
            viewModel.setAutoLaunchDelaySeconds(it)
        },
        onPersonaChange = viewModel::setPersona,
        onLanguageChange = {
            language = it
            viewModel.setConversationLanguage(it)
        },
        onScreenCardsEnabledChange = {
            screenCards = it
            viewModel.setScreenCardsEnabled(it)
        },
        onRecognitionEnabledChange = viewModel::setRecognitionEnabled,
        onOpenMemory = onOpenMemory,
        onOpenCabinMembers = onOpenCabinMembers,
        onOpenUsage = onOpenUsage,
        onOpenPlans = onOpenPlans,
        onBack = onBack,
        accountEmail = accountEmail,
        accountBusy = accountBusy,
        onSignOut = viewModel::signOut,
        onDeleteAccount = { confirmDelete = true }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    autoLaunchEnabled: Boolean,
    autoLaunchDelaySeconds: Int,
    persona: DrivePersona,
    language: ConversationLanguage,
    screenCardsEnabled: Boolean,
    recognitionEnabled: Boolean,
    memberCount: Int,
    onAutoLaunchEnabledChange: (Boolean) -> Unit,
    onAutoLaunchDelayChange: (Int) -> Unit,
    onPersonaChange: (DrivePersona) -> Unit,
    onLanguageChange: (ConversationLanguage) -> Unit,
    onScreenCardsEnabledChange: (Boolean) -> Unit,
    onRecognitionEnabledChange: (Boolean) -> Unit,
    onOpenMemory: () -> Unit,
    onOpenCabinMembers: () -> Unit,
    onOpenUsage: () -> Unit,
    onOpenPlans: () -> Unit,
    onBack: () -> Unit,
    planOverride: Plan? = null,
    onPlanOverrideChange: (Plan?) -> Unit = {},
    accountEmail: String? = null,
    accountBusy: Boolean = false,
    onSignOut: () -> Unit = {},
    onDeleteAccount: () -> Unit = {}
) {
    // System back returns to EMO's face, like the "← Back" button; without it the gesture fell
    // through to the Activity and closed the app.
    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { TextButton(onClick = onBack) { Text("← Back") } }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            Text("Drive mode", style = MaterialTheme.typography.titleMedium)
            Text(
                "How much of a presence EMO is. You can also just say \"EMO, road trip mode\".",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in DrivePersona.entries) {
                    FilterChip(
                        selected = option == persona,
                        onClick = { onPersonaChange(option) },
                        label = { Text(option.label) }
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(persona.description, style = MaterialTheme.typography.bodySmall)

            Spacer(Modifier.height(28.dp))

            Text("Language", style = MaterialTheme.typography.titleMedium)
            Text(
                "What EMO listens for and speaks back in. Takes effect next time you start talking.",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in ConversationLanguage.entries) {
                    FilterChip(
                        selected = option == language,
                        onClick = { onLanguageChange(option) },
                        label = { Text(option.label) }
                    )
                }
            }

            Spacer(Modifier.height(28.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Open when connecting to your car", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "EMO opens itself a little after the phone connects to your car's Bluetooth.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(checked = autoLaunchEnabled, onCheckedChange = onAutoLaunchEnabledChange)
            }

            if (autoLaunchEnabled) {
                Spacer(Modifier.height(24.dp))
                Text(
                    "Wait ${autoLaunchDelaySeconds}s before opening",
                    style = MaterialTheme.typography.bodyLarge
                )
                Slider(
                    value = autoLaunchDelaySeconds.toFloat(),
                    onValueChange = { onAutoLaunchDelayChange((it / 5).toInt() * 5) },
                    valueRange = 0f..60f,
                    steps = 11
                )
            }

            Spacer(Modifier.height(28.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Show things on screen", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Photos, maps, nearby places, web results and videos pop up above EMO's face " +
                            "when you ask. Only while the car is parked.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(checked = screenCardsEnabled, onCheckedChange = onScreenCardsEnabledChange)
            }

            Spacer(Modifier.height(28.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Recognize cabin members", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Let EMO tell who's in the car. Face data stays on this phone — nothing is uploaded.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(checked = recognitionEnabled, onCheckedChange = onRecognitionEnabledChange)
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Cabin members", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (memberCount == 0) "Nobody enrolled yet" else "$memberCount enrolled",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                TextButton(onClick = onOpenCabinMembers) { Text("Manage") }
            }

            Spacer(Modifier.height(28.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("What EMO remembers", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Everything it has kept about you, and the shared history so far. Delete anything.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                TextButton(onClick = onOpenMemory) { Text("Open") }
            }

            Spacer(Modifier.height(20.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Plans", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "See what each plan includes and change yours.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                TextButton(onClick = onOpenPlans) { Text("Open") }
            }

            Spacer(Modifier.height(20.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Usage & cost", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "What EMO's voice conversations have cost, per day, per conversation and per shift.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                TextButton(onClick = onOpenUsage) { Text("Open") }
            }

            if (accountEmail != null) {
                Spacer(Modifier.height(28.dp))
                Text("Account", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (accountEmail.isBlank()) "Signed in" else "Signed in as $accountEmail",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onSignOut, enabled = !accountBusy) {
                        Text(if (accountBusy) "Please wait…" else "Sign out")
                    }
                    TextButton(onClick = onDeleteAccount, enabled = !accountBusy) {
                        Text("Delete my account", color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            if (BuildConfig.DEBUG) {
                Spacer(Modifier.height(28.dp))
                Text("Plan override (debug)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Forces a plan on this build instead of what Google Play says.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = planOverride == null,
                        onClick = { onPlanOverrideChange(null) },
                        label = { Text("None") }
                    )
                    for (option in Plan.entries) {
                        FilterChip(
                            selected = option == planOverride,
                            onClick = { onPlanOverrideChange(option) },
                            label = { Text(option.name.lowercase().replaceFirstChar { it.uppercase() }) }
                        )
                    }
                }
            }
        }
    }
}
