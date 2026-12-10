package com.amit.emopal.presentation.account

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/** The final sync before sign-out failed: say what isn't saved and let the driver choose. */
@Composable
fun SignOutDialog(onRetry: () -> Unit, onSignOutAnyway: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Some of EMO's memory isn't saved to your account yet.") },
        text = { Text("If you sign out now, what isn't saved is lost from this phone.") },
        confirmButton = { TextButton(onClick = onRetry) { Text("Connect and try again") } },
        dismissButton = { TextButton(onClick = onSignOutAnyway) { Text("Sign out anyway") } },
    )
}
