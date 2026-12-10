package com.amit.emopal.presentation.account

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

@Composable
fun DeleteAccountDialog(onDelete: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Delete your account?") },
        text = {
            Text(
                "This deletes your EMO account and everything EMO remembers about you. " +
                    "If you have a subscription, cancel it in Google Play too."
            )
        },
        confirmButton = { TextButton(onClick = onDelete) { Text("Delete my account") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
