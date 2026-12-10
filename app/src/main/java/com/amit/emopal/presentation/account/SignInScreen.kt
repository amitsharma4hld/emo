package com.amit.emopal.presentation.account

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
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CalmFace()
        Spacer(Modifier.height(32.dp))
        if (!configured) {
            Text(
                "Sign-in isn't set up in this build",
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
        }
        Button(onClick = onSignIn, enabled = configured && !busy) { Text("Continue with Google") }
        if (error != null) {
            Spacer(Modifier.height(12.dp))
            Text(error, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
        if (debugBypass != null) {
            TextButton(onClick = debugBypass) { Text("Continue without account (debug)") }
        }
        Spacer(Modifier.height(16.dp))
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
