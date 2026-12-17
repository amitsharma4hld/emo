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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.WorkspacePremium
import com.amit.emopal.presentation.components.EmoCard
import com.amit.emopal.presentation.components.EmoChip
import com.amit.emopal.presentation.components.EmoTopBar
import com.amit.emopal.presentation.components.InitialAvatar
import com.amit.emopal.presentation.components.LinkCard
import com.amit.emopal.presentation.components.SectionHeader
import com.amit.emopal.presentation.components.ToggleCard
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
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { EmoTopBar(title = "Settings", onBack = onBack) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader(
                    "Drive mode",
                    "How much of a presence EMO is. You can also just say \"EMO, road trip mode\"."
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (option in DrivePersona.entries) {
                        EmoChip(option.label, selected = option == persona, onClick = { onPersonaChange(option) })
                    }
                }
                Text(persona.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader(
                    "Language",
                    "What EMO listens for and speaks back in. Takes effect next time you start talking."
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (option in ConversationLanguage.entries) {
                        EmoChip(option.chipLabel, selected = option == language, onClick = { onLanguageChange(option) })
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ToggleCard(
                    "Open when connecting to your car",
                    "EMO opens itself a little after the phone connects to your car's Bluetooth.",
                    autoLaunchEnabled,
                    onAutoLaunchEnabledChange
                )
                if (autoLaunchEnabled) {
                    EmoCard {
                        Text("Wait ${autoLaunchDelaySeconds}s before opening", style = MaterialTheme.typography.titleSmall)
                        Slider(
                            value = autoLaunchDelaySeconds.toFloat(),
                            onValueChange = { onAutoLaunchDelayChange((it / 5).toInt() * 5) },
                            valueRange = 0f..60f,
                            steps = 11
                        )
                    }
                }
                ToggleCard(
                    "Show things on screen",
                    "Photos, maps, nearby places, web results and videos pop up above EMO's face " +
                        "when you ask. Only while the car is parked.",
                    screenCardsEnabled,
                    onScreenCardsEnabledChange
                )
                ToggleCard(
                    "Recognize cabin members",
                    "Let EMO tell who's in the car. Face data stays on this phone — nothing is uploaded.",
                    recognitionEnabled,
                    onRecognitionEnabledChange
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LinkCard(
                    "Cabin members",
                    if (memberCount == 0) "Nobody enrolled yet" else "$memberCount enrolled",
                    "Manage",
                    onOpenCabinMembers,
                    icon = Icons.Outlined.Groups
                )
                LinkCard(
                    "What EMO remembers",
                    "Everything it has kept about you, and the shared history so far.",
                    "Open",
                    onOpenMemory,
                    icon = Icons.Outlined.Psychology
                )
                LinkCard("Plans", "See what each plan includes and change yours.", "Open", onOpenPlans, icon = Icons.Outlined.WorkspacePremium)
                LinkCard(
                    "Usage & cost",
                    "Voice spend per day, per conversation and per shift.",
                    "Open",
                    onOpenUsage,
                    icon = Icons.Outlined.Insights
                )
            }

            if (accountEmail != null) {
                EmoCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        InitialAvatar(accountEmail.ifBlank { "?" })
                        Column(Modifier.weight(1f)) {
                            Text("Google Account", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (accountEmail.isBlank()) "Signed in" else "Signed in as $accountEmail",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onSignOut, enabled = !accountBusy) {
                            Text(if (accountBusy) "Please wait…" else "Sign out")
                        }
                        TextButton(onClick = onDeleteAccount, enabled = !accountBusy) {
                            Text("Delete my account", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            if (BuildConfig.DEBUG) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeader("Plan override (debug)", "Forces a plan on this build instead of what Google Play says.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EmoChip("None", selected = planOverride == null, onClick = { onPlanOverrideChange(null) })
                        for (option in Plan.entries) {
                            EmoChip(
                                option.name.lowercase().replaceFirstChar { it.uppercase() },
                                selected = option == planOverride,
                                onClick = { onPlanOverrideChange(option) }
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** The Hindi setting is also what onboarding's "Hinglish" saves (LanguageChoice.HINGLISH): EMO
 *  follows Hindi, English or a mix turn by turn, the setting only steers the recognizer. Settings
 *  says so. UI only: the prompt still reads [ConversationLanguage.label]. */
private val ConversationLanguage.chipLabel: String
    get() = if (this == ConversationLanguage.HINDI) "Hindi / Hinglish" else label
