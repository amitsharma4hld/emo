package com.amit.emopal.presentation.account

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.window.DialogProperties

/** First sign-in on a phone that already has EMO's memory, to an account that has some too. Asked once. */
@Composable
fun RestoreDialog(onRestore: () -> Unit, onKeepLocal: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text("Restore your EMO from your account?") },
        text = {
            Text(
                "Your account already has EMO's memory from another phone. Yes replaces what EMO " +
                    "remembers on this phone with it. No keeps this phone's memory and adds it to your account."
            )
        },
        confirmButton = { TextButton(onClick = onRestore) { Text("Yes") } },
        dismissButton = { TextButton(onClick = onKeepLocal) { Text("No") } },
    )
}
