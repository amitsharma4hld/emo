package com.amit.emopal.presentation.account

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import com.amit.emopal.presentation.components.EmoPill
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.amit.emopal.BuildConfig
import com.amit.emopal.domain.model.Mood
import com.amit.emopal.domain.service.FaceExpression
import com.amit.emopal.domain.service.FaceIntensity
import com.amit.emopal.presentation.components.EmoFace

@Composable
private fun CalmFace() {
    EmoFace(
        expression = FaceExpression.forMood(Mood.CONTENT, FaceIntensity.CALM),
        mood = Mood.CONTENT,
        reaction = null,
        onTap = {},
    )
}

@Composable
fun SignInScreen(
    configured: Boolean,
    busy: Boolean,
    error: String?,
    onSignIn: () -> Unit,
    debugBypass: (() -> Unit)?,
) {
    val uri = LocalUriHandler.current
    // No Surface sits behind this screen, so text without its own colour would fall back to black
    // on the dark background ("EMO" and the headline were unreadable). Give it the theme's colour.
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("EMO", style = MaterialTheme.typography.displayMedium)
            EmoPill("CO-PILOT")
        }
        Spacer(Modifier.height(24.dp))
        CalmFace()
        Spacer(Modifier.height(24.dp))
        Text(
            "Your co-pilot on the dashboard",
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Talks with you in Hindi or English, runs maps and music, and watches for sleepiness on long drives.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(32.dp))
        if (!configured) {
            Text(
                "Sign-in isn't set up in this build",
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
        }
        Button(
            onClick = onSignIn,
            enabled = configured && !busy,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = MaterialTheme.shapes.large,
        ) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            } else {
                Text("Continue with Google", style = MaterialTheme.typography.labelLarge)
            }
        }
        if (error != null) {
            Spacer(Modifier.height(12.dp))
            Text(error, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
        if (debugBypass != null) {
            TextButton(onClick = debugBypass) { Text("Continue without account (debug)") }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
            Text(
                "Face and wake-word data stay on this phone",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (BuildConfig.PRIVACY_URL.isNotBlank()) {
                TextButton(onClick = { uri.openUri(BuildConfig.PRIVACY_URL) }) { Text("Privacy") }
            }
            if (BuildConfig.TERMS_URL.isNotBlank()) {
                TextButton(onClick = { uri.openUri(BuildConfig.TERMS_URL) }) { Text("Terms") }
            }
        }
    }
    }
}

/** Shown while the backend hasn't answered and there's no usable cache; retries run behind it. */
@Composable
fun CheckingScreen() {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CalmFace()
        Spacer(Modifier.height(32.dp))
        CircularProgressIndicator()
    }
}
