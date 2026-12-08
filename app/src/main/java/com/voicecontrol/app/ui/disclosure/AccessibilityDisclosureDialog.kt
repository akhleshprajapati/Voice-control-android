package com.voicecontrol.app.ui.disclosure

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

@Composable
fun AccessibilityDisclosureDialog(
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDecline,
        title = { Text("Accessibility Permission") },
        text = {
            Text(
                "Voice Control uses Android's Accessibility Service only to read visible buttons " +
                    "and perform taps, typing, scrolling, and navigation when you speak a command.\n\n" +
                    "• 100% offline: screen data never leaves your phone.\n" +
                    "• Lock screens, passwords, UPI/banking apps, and harmful actions are permanently blocked."
            )
        },
        confirmButton = {
            Button(onClick = onAccept) {
                Text("Agree & Open Settings")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDecline) {
                Text("Decline")
            }
        }
    )
}
