package com.amit.emopal.presentation.account

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.amit.emopal.domain.account.LanguageChoice

/** First-run question. Can't be dismissed: the driver picks one of three large buttons. */
@Composable
fun LanguagePickerDialog(onChoose: (LanguageChoice) -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text("Which language should EMO speak?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
                for ((choice, label) in OPTIONS) {
                    Button(
                        onClick = { onChoose(choice) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                    ) { Text(label) }
                }
            }
        },
        confirmButton = {},
    )
}

private val OPTIONS = listOf(
    LanguageChoice.HINDI to "हिंदी",
    LanguageChoice.HINGLISH to "Hinglish",
    LanguageChoice.ENGLISH to "English",
)
