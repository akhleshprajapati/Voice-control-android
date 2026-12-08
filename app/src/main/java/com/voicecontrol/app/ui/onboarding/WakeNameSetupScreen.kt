package com.voicecontrol.app.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun WakeNameSetupScreen(
    initialName: String,
    isFirstTime: Boolean,
    onSaveName: (String) -> Unit,
    onCancel: (() -> Unit)? = null
) {
    var inputName by remember(initialName) { mutableStateOf(initialName) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = if (isFirstTime) "Name Your Assistant" else "Change Assistant Name",
            style = MaterialTheme.typography.headlineMedium
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "Say this name anytime to wake your assistant offline. It stays saved until you open this app and change it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(24.dp))

        OutlinedTextField(
            value = inputName,
            onValueChange = {
                inputName = it
                errorMessage = null
            },
            label = { Text("Calling name (e.g., Hey Atlas)") },
            singleLine = true,
            isError = errorMessage != null,
            supportingText = {
                Text(
                    text = errorMessage ?: "Tip: Use 1 or 2 clear English words (e.g., Hey Nova, Jarvis)."
                )
            },
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(20.dp))

        Button(
            onClick = {
                val cleaned = inputName.trim().replace(Regex("\\s+"), " ")
                if (cleaned.length < 2) {
                    errorMessage = "Please enter at least 2 letters."
                } else if (!cleaned.all { it.isLetter() || it == ' ' }) {
                    errorMessage = "Use letters and spaces only."
                } else {
                    onSaveName(cleaned)
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(text = if (isFirstTime) "Save & Continue" else "Save New Name")
        }

        if (!isFirstTime && onCancel != null) {
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Cancel")
            }
        }
    }
}
