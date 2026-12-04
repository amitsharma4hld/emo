package com.amit.emopal.presentation.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amit.emopal.presentation.components.EmoFace
import com.amit.emopal.presentation.components.PhotoCountdownOverlay
import com.amit.emopal.presentation.components.ScreenCardPanel
import com.amit.emopal.presentation.theme.EmoPalTheme

/**
 * A Flip's cover screen is a couple of centimetres square — no room for the title or a status
 * row. This exists so the pet is still there with the phone closed: say "Hey EMO" or tap to
 * say hi, same as the main screen, just with nothing else competing for the space.
 */
@Composable
fun CoverHomeRoute(viewModel: HomeViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.ensureListening() }
    CoverHomeScreen(state = state, onIntent = viewModel::onIntent)
}

@Composable
fun CoverHomeScreen(state: HomeUiState, onIntent: (HomeIntent) -> Unit) {
    // Same reasoning as HomeScreen's BackHandler — otherwise there's no way back to Emo from a
    // card short of relaunching the app.
    BackHandler(enabled = state.screenCard != null) {
        onIntent(HomeIntent.CloseScreenCard)
    }

    val snackbarHostState = remember { SnackbarHostState() }

    // Same recovery/error surface HomeScreen has — without it a session-ended message (e.g. a
    // stuck-conversation recovery) lands on HomeUiState.message but is never actually shown while
    // folded, silently invisible instead of telling the driver to say "Hey EMO" again.
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it)
            onIntent(HomeIntent.MessageShown)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    EmoFace(
                        expression = state.expression,
                        mood = state.mood,
                        reaction = state.reaction,
                        speakingAmplitude = if (state.conversationStatus == ConversationStatus.SPEAKING) 0.6f else 0f,
                        onTap = { onIntent(HomeIntent.Pet) }
                    )
                }

                Text(
                    text = when {
                        // Once there's something to caption, show what it actually said rather than a
                        // generic "speaking" label — that's the whole point of a subtitle.
                        state.conversationStatus == ConversationStatus.SPEAKING && state.transcript != null ->
                            state.transcript
                        state.conversationStatus == ConversationStatus.LISTENING -> "Listening…"
                        else -> state.transcript ?: state.name
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    modifier = Modifier.padding(top = 2.dp, bottom = 2.dp)
                )
            }

            // Same visible countdown and cards as the full screen — a folded Flip taking a selfie
            // off its cover screen is exactly the case the photo card is for. No room to share
            // the cover with the face, so a card takes all of it until closed.
            state.photoCountdown?.let { count -> PhotoCountdownOverlay(count = count) }
            state.screenCard?.let { card ->
                ScreenCardPanel(
                    card = card,
                    onClose = { onIntent(HomeIntent.CloseScreenCard) },
                    onNavigate = { onIntent(HomeIntent.NavigateTo(it)) },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Preview
@Composable
private fun CoverHomeScreenPreview() {
    EmoPalTheme {
        CoverHomeScreen(
            state = HomeUiState(
                name = "EMO",
                conversationStatus = ConversationStatus.LISTENING
            ),
            onIntent = {}
        )
    }
}
