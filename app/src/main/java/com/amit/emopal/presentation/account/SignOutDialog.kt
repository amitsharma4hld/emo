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

/** Suspended accounts can't sync: signing out removes what this phone holds, unsaved memory included. */
@Composable
fun SuspendedSignOutDialog(onSignOutAnyway: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Sign out?") },
        text = {
            Text(
                "Your account can't save anything right now, so any of EMO's memory on this phone that " +
                    "isn't saved to your account yet will be removed when you sign out."
            )
        },
        confirmButton = { TextButton(onClick = onSignOutAnyway) { Text("Sign out anyway") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
