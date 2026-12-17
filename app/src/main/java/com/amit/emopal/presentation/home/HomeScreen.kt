package com.amit.emopal.presentation.home

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import com.amit.emopal.presentation.components.EmoPill
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.TextButton
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amit.emopal.domain.model.Mood
import com.amit.emopal.domain.model.SystemSettingsRequest
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.presentation.components.EmoFace
import com.amit.emopal.presentation.components.PhotoCountdownOverlay
import com.amit.emopal.presentation.components.ScreenCardPanel

/**
 * Route = the stateful shell that owns the ViewModel. Screen = a pure function of state.
 * Splitting them is what lets the screen be previewed and tested without Hilt or a database.
 *
 * [externalOpener] carries an LLM opener hint in from a tapped
 * [com.amit.emopal.service.ProactiveNudgeWorker] notification — consumed once, then cleared via
 * [onExternalOpenerConsumed] so a later recomposition (rotation, a second resume) doesn't reopen
 * the session a second time.
 */
@Composable
fun HomeRoute(
    viewModel: HomeViewModel = hiltViewModel(),
    externalOpener: String? = null,
    onExternalOpenerConsumed: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenPlans: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // Covers the first-launch race: permissions aren't granted yet when the ViewModel is first
    // created, but answering the system prompt resumes this screen right after — that's the
    // actual moment a just-granted permission is safe to act on.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.ensureListening()
        viewModel.refreshCapped()
    }
    LaunchedEffect(externalOpener) {
        if (externalOpener != null) {
            viewModel.openFromNotification(externalOpener)
            onExternalOpenerConsumed()
        }
    }
    val context = LocalContext.current
    // Phone-action permissions: EMO has already said "tap allow" out loud before this fires, and
    // asks the person to repeat the request afterwards — the original tool call has long returned.
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }
    LaunchedEffect(state.systemSettingsRequest) {
        // Notification Access has no runtime-permission dialog — the only way to grant it is this
        // settings screen. EMO already explained why in speech (see ExecuteCommandUseCase) before
        // this fires; declining just leaves today's fire-and-forget behaviour in place.
        when (state.systemSettingsRequest) {
            SystemSettingsRequest.NOTIFICATION_ACCESS -> {
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                viewModel.onIntent(HomeIntent.SystemSettingsRequestShown)
            }
            SystemSettingsRequest.PHONE_PERMISSIONS -> {
                permissionLauncher.launch(
                    arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
                )
                viewModel.onIntent(HomeIntent.SystemSettingsRequestShown)
            }
            SystemSettingsRequest.CALENDAR_PERMISSIONS -> {
                permissionLauncher.launch(
                    arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
                )
                viewModel.onIntent(HomeIntent.SystemSettingsRequestShown)
            }
            null -> Unit
        }
    }
    val liveHud by viewModel.liveHud.collectAsStateWithLifecycle()
    val capped by viewModel.capped.collectAsStateWithLifecycle()
    Box(modifier = Modifier.fillMaxSize()) {
        HomeScreen(
            state = state,
            onIntent = viewModel::onIntent,
            onOpenSettings = onOpenSettings,
            capped = capped,
            onOpenPlans = onOpenPlans
        )
        if (com.amit.emopal.BuildConfig.DEBUG) {
            liveHud?.let { LiveTimingHud(it, Modifier.align(Alignment.TopStart)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    onIntent: (HomeIntent) -> Unit,
    onOpenSettings: () -> Unit = {},
    capped: Boolean = false,
    onOpenPlans: () -> Unit = {}
) {
    val snackbarHostState = remember { SnackbarHostState() }

    // Without this, Back while a card is up exits the screen entirely instead of just
    // dropping the card — there'd be no way back to Emo short of relaunching the app.
    BackHandler(enabled = state.screenCard != null) {
        onIntent(HomeIntent.CloseScreenCard)
    }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it)
            onIntent(HomeIntent.MessageShown)
        }
    }

    // No text worth reading and no button worth aiming at once the car's actually moving —
    // captions fade out at speed, the same rule Drive Mode used to enforce on its own screen.
    val moving = state.driving.isMoving && !state.driving.isCrawling
    // Never set while moving — HomeViewModel takes it down the moment the car moves.
    val card = state.screenCard

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(padding)
                    .padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(24.dp))

                // A settings screen is one more thing to look at and tap — no business being
                // visible once the car is actually moving, same reasoning as the transcript below.
                if (!moving) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Proof-of-life for cabin-member recognition — shown whenever anyone's
                        // identified, solo or not, since "it's Amit" is worth knowing even alone.
                        // Gated on !moving only, not DrivingState.Parked: DrivingState.Unknown (no
                        // fix yet, e.g. indoors) is common and shouldn't hide a result EMO already
                        // has. Managing who's enrolled lives in Settings, not here.
                        FlowRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for (name in state.identifiedOccupants) EmoPill(name, icon = Icons.Outlined.Face)
                            if (state.identifiedOccupants.isEmpty() && state.driving == DrivingState.Parked && state.occupants > 1) {
                                EmoPill("${state.occupants} of you in here", icon = Icons.Outlined.Groups)
                            }
                        }
                        Surface(
                            onClick = onOpenSettings,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.size(44.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Outlined.Settings,
                                    contentDescription = "Open settings",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }

                if (capped && !moving) {
                    CappedBanner(onOpenPlans)
                    Spacer(Modifier.height(8.dp))
                }

                Text(
                    text = state.name.uppercase(),
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )

                if (state.conversationStatus != null) {
                    Spacer(Modifier.height(12.dp))
                    ConversationStatusIndicator(state.conversationStatus)
                }

                Spacer(Modifier.weight(1f))

                EmoFace(
                    expression = state.expression,
                    mood = state.mood,
                    reaction = state.reaction,
                    speakingAmplitude = if (state.conversationStatus == ConversationStatus.SPEAKING) 0.6f else 0f,
                    onTap = { onIntent(HomeIntent.Pet) }
                )

                Spacer(Modifier.height(20.dp))

                if (!moving) {
                    Text(
                        text = state.transcript ?: state.mood.caption(state.name),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (state.game != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "${state.game.kind.displayName} · ${state.game.scoreLine()}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                }

                Spacer(Modifier.weight(1f))

                if (!moving) {
                    VoiceDock(
                        talking = state.conversationStatus != null,
                        mute = state.mute,
                        onTalk = { onIntent(HomeIntent.Pet) },
                        onMute = { minutes -> onIntent(HomeIntent.MuteFor(minutes)) },
                        onUnmute = { onIntent(HomeIntent.Unmute) }
                    )
                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        // Floats over Emo rather than pushing it aside — the screen underneath doesn't move, the
        // card just sits on top of it until closed. The last card is remembered through the exit
        // animation so it slides away showing what it was, not an empty box.
        var shownCard by remember { mutableStateOf(card) }
        if (card != null) shownCard = card
        AnimatedVisibility(
            visible = card != null,
            enter = slideInVertically { it / 3 } + fadeIn(),
            exit = slideOutVertically { it / 3 } + fadeOut(),
            modifier = Modifier
                .align(Alignment.Center)
                .statusBarsPadding()
                .padding(horizontal = 16.dp)
                .fillMaxWidth()
                // A ceiling, not a size — the card itself decides how tall it is (ScreenCardPanel).
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.72f).dp)
        ) {
            shownCard?.let {
                ScreenCardPanel(
                    card = it,
                    onClose = { onIntent(HomeIntent.CloseScreenCard) },
                    onNavigate = { destination -> onIntent(HomeIntent.NavigateTo(destination)) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        state.photoCountdown?.let { count -> PhotoCountdownOverlay(count = count) }
    }
}

/**
 * The only clue a live voice session gives you for free is audio — nothing on screen says
 * whether it's your turn to talk or the model's. This is that missing turn signal.
 */
@Composable
private fun ConversationStatusIndicator(status: ConversationStatus) {
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(700, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )
    val color = MaterialTheme.colorScheme.primary

    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .graphicsLayer { alpha = pulse }
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = when (status) {
                ConversationStatus.LISTENING -> "Listening…"
                ConversationStatus.SPEAKING -> "Emo is speaking…"
            },
            style = MaterialTheme.typography.labelMedium,
            color = color
        )
    }
}

/**
 * Copy is written from the pet's side of the screen and says what to do next, not how the
 * simulation works. "Hungry (28%)" is a debug readout; "Something to eat?" is a companion.
 */
private fun Mood.caption(name: String): String = when (this) {
    Mood.CONTENT -> "Say \"Hey EMO\" or tap to say hi."
    Mood.DELIGHTED -> "$name is delighted you're here."
    Mood.EXCITED -> "$name can't sit still."
    Mood.CURIOUS -> "$name wants to know more."
    Mood.PLAYFUL -> "$name is in a playful mood."
    Mood.SURPRISED -> "Wait… what?"
    Mood.CONFUSED -> "$name didn't quite get that."
    Mood.PROUD -> "$name is proud of you."
    Mood.SHY -> "Okay… stop. You're making $name blush."
    Mood.ANNOYED -> "That was unnecessary."
    Mood.CONCERNED -> "$name is keeping it low-key right now."
    Mood.FOCUSED -> "$name is watching the road with you."
    Mood.BORED -> "It's been quiet in here…"
    Mood.SLEEPY -> "$name is getting sleepy."
    Mood.ASLEEP -> "Zzz… tap to wake $name."
}

/** Shown when today's conversations are used up; safety, music and navigation keep working. */
@Composable
private fun CappedBanner(onOpenPlans: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Today's chats are used up. Music, directions and the sleepiness watch still work.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onOpenPlans) { Text("See plans") }
    }
}

/**
 * The Stitch voice dock: one pill with a waveform and "Tap to speak" (same action as tapping the
 * face: starts a conversation, or ends the open one), and a Mute chip that makes EMO ignore
 * "Hey EMO" until it's tapped again.
 */
@Composable
private fun VoiceDock(
    talking: Boolean,
    mute: com.amit.emopal.domain.service.MuteController.Mute?,
    onTalk: () -> Unit,
    onMute: (minutes: Int) -> Unit,
    onUnmute: () -> Unit
) {
    val mint = MaterialTheme.colorScheme.primary
    // Stitch's pillBorderPulse: while a conversation is open the pill's border turns mint and a
    // mint glow breathes between 10dp at 35% and 18dp at 60%, every 2.4s.
    val breath by rememberInfiniteTransition(label = "dockGlow").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "dockBreath"
    )
    val glow by animateFloatAsState(if (talking) 1f else 0f, tween(300), label = "dockGlowOn")
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            lerp(MaterialTheme.colorScheme.outlineVariant, mint.copy(alpha = 0.9f), glow)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                if (glow <= 0f) return@drawBehind
                val radius = (10f + 8f * breath).dp.toPx()
                val alpha = (0.35f + 0.25f * breath) * glow
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = mint.copy(alpha = alpha).toArgb()
                    maskFilter = android.graphics.BlurMaskFilter(radius, android.graphics.BlurMaskFilter.Blur.NORMAL)
                }
                drawIntoCanvas {
                    it.nativeCanvas.drawRoundRect(
                        0f, 0f, size.width, size.height, size.height / 2, size.height / 2, paint
                    )
                }
            }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .clip(CircleShape)
                    .clickable(onClickLabel = if (talking) "End conversation" else "Talk to EMO", onClick = onTalk)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Waveform(active = talking)
                Text(
                    if (talking) "Listening…" else "Tap to speak",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (talking) mint else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
            }
            MuteChip(mute = mute, onMute = onMute, onUnmute = onUnmute)
        }
    }
}

/**
 * Mute: a tap mutes for 5 minutes (or unmutes), a long press picks 5 min / 20 min / 1 hr / 1 day.
 * While muted, a mint ring around the chip runs down like a reverse clock and the chip shows the
 * time left; at zero EMO answers "Hey EMO" again by itself. A voice "mute for 20 minutes" shows
 * here too: it's the same mute.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MuteChip(
    mute: com.amit.emopal.domain.service.MuteController.Mute?,
    onMute: (minutes: Int) -> Unit,
    onUnmute: () -> Unit
) {
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis(), mute) {
        while (mute != null && System.currentTimeMillis() < mute.until) {
            value = System.currentTimeMillis()
            kotlinx.coroutines.delay(250)
        }
        value = System.currentTimeMillis()
    }
    val remaining = mute?.let { it.until - now } ?: 0L
    val muted = remaining > 0
    val fraction by animateFloatAsState(
        if (muted && mute != null) muteRingFraction(remaining, mute.totalMs) else 0f,
        tween(250, easing = LinearEasing),
        label = "muteRing"
    )
    var choosing by remember { mutableStateOf(false) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val mint = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.outlineVariant

    Box {
        Row(
            modifier = Modifier
                .heightIn(min = 40.dp)
                .drawWithContent {
                    drawContent()
                    // The pill's outline, then the part still left drawn over it in mint, starting at
                    // the top centre and running clockwise; it shrinks back towards the start.
                    val stroke = 2.5.dp.toPx()
                    val inset = stroke / 2
                    val outline = androidx.compose.ui.graphics.Path().apply {
                        addRoundRect(
                            androidx.compose.ui.geometry.RoundRect(
                                inset, inset, size.width - inset, size.height - inset,
                                androidx.compose.ui.geometry.CornerRadius(size.height / 2 - inset)
                            )
                        )
                    }
                    drawPath(outline, if (muted) mint.copy(alpha = 0.18f) else track,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(if (muted) stroke else 1.dp.toPx()))
                    if (fraction > 0f) {
                        val ring = topCentreLoop(size.width, size.height, inset)
                        val measure = androidx.compose.ui.graphics.PathMeasure().apply { setPath(ring, false) }
                        val left = androidx.compose.ui.graphics.Path()
                        measure.getSegment(0f, measure.length * fraction, left, true)
                        drawPath(left, mint, style = androidx.compose.ui.graphics.drawscope.Stroke(
                            stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                    }
                }
                .clip(CircleShape)
                .background(if (muted) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
                .combinedClickable(
                    onClickLabel = if (muted) "Unmute" else "Mute for 5 minutes",
                    onLongClickLabel = "Choose how long to mute",
                    onLongClick = {
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        choosing = true
                    },
                    onClick = { if (muted) onUnmute() else onMute(MuteChoices.first().minutes) }
                )
                .semantics {
                    stateDescription = if (muted) "Muted, ${muteTimeLeft(remaining)} left" else "Not muted"
                }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val tint = if (muted) mint else MaterialTheme.colorScheme.onSurfaceVariant
            Icon(Icons.Outlined.MicOff, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
            Text(
                if (muted) muteTimeLeft(remaining) else "Mute",
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = tint,
                maxLines = 1
            )
        }
        androidx.compose.material3.DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
            Text(
                "Mute EMO for",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            MuteChoices.forEach { choice ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(choice.label) },
                    onClick = { choosing = false; onMute(choice.minutes) }
                )
            }
            if (muted) {
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text("Unmute now", color = mint) },
                    onClick = { choosing = false; onUnmute() }
                )
            }
        }
    }
}

/** The pill's outline as one open loop from the top centre, clockwise, back to the top centre. */
private fun topCentreLoop(w: Float, h: Float, inset: Float): androidx.compose.ui.graphics.Path {
    val r = h / 2 - inset
    val left = inset + r
    val right = w - inset - r
    val top = inset
    val bottom = h - inset
    return androidx.compose.ui.graphics.Path().apply {
        moveTo(w / 2, top)
        lineTo(right, top)
        arcTo(androidx.compose.ui.geometry.Rect(right - r, top, right + r, bottom), -90f, 180f, false)
        lineTo(left, bottom)
        arcTo(androidx.compose.ui.geometry.Rect(left - r, top, left + r, bottom), 90f, 180f, false)
        lineTo(w / 2, top)
    }
}

/** Five mint bars, as in Stitch; they pulse while a conversation is open. */
@Composable
private fun Waveform(active: Boolean) {
    val heights = listOf(12, 20, 16, 24, 12)
    val pulse by rememberInfiniteTransition(label = "wave").animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(420, easing = LinearEasing), RepeatMode.Reverse),
        label = "waveScale"
    )
    Row(
        modifier = Modifier.height(24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        heights.forEachIndexed { i, h ->
            val scale = if (active) (if (i % 2 == 0) pulse else 1.55f - pulse) else 1f
            Box(
                Modifier
                    .width(4.dp)
                    .height((h * scale).coerceIn(6f, 24f).dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}
