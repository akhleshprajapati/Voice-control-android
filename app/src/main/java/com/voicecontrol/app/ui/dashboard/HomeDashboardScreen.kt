package com.voicecontrol.app.ui.dashboard

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.voicecontrol.app.data.ListenTriggerMode
import com.voicecontrol.app.data.OutputMode
import com.voicecontrol.app.ui.disclosure.AccessibilityDisclosureDialog

@Composable
fun HomeDashboardScreen(
    assistantName: String,
    outputMode: OutputMode,
    triggerMode: ListenTriggerMode,
    isAccessibilityConnected: Boolean,
    isVoiceRunning: Boolean,
    voiceStatusText: String,
    lastTranscript: String,
    lastResult: String,
    onChangeNameClick: () -> Unit,
    onSelectOutputMode: (OutputMode) -> Unit,
    onSelectTriggerMode: (ListenTriggerMode) -> Unit,
    onToggleVoiceService: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit
) {
    var showDisclosure by remember { mutableStateOf(false) }

    if (showDisclosure) {
        AccessibilityDisclosureDialog(
            onAccept = { showDisclosure = false; onOpenAccessibilitySettings() },
            onDecline = { showDisclosure = false }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = "Voice Control", style = MaterialTheme.typography.headlineMedium)

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = "Saved Wake Name", style = MaterialTheme.typography.labelLarge)
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = "\"$assistantName\"", style = MaterialTheme.typography.headlineSmall)
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(onClick = onChangeNameClick) { Text("Change Name") }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = "Listening Mode", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = triggerMode == ListenTriggerMode.ALWAYS_ON,
                        onClick = { onSelectTriggerMode(ListenTriggerMode.ALWAYS_ON) },
                        label = { Text("Always On") }
                    )
                    FilterChip(
                        selected = triggerMode == ListenTriggerMode.ON_DEMAND,
                        onClick = { onSelectTriggerMode(ListenTriggerMode.ON_DEMAND) },
                        label = { Text("On-Demand Shortcut") }
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (triggerMode == ListenTriggerMode.ALWAYS_ON)
                        "Stays listening offline for \"$assistantName\"."
                    else
                        "Mic stays OFF until you tap the Accessibility Shortcut button, runs 1 command, then turns OFF.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(16.dp))
                Text(text = "Output Feedback", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = outputMode == OutputMode.VOICE,
                        onClick = { onSelectOutputMode(OutputMode.VOICE) },
                        label = { Text("Voice") }
                    )
                    FilterChip(
                        selected = outputMode == OutputMode.TEXT,
                        onClick = { onSelectOutputMode(OutputMode.TEXT) },
                        label = { Text("Text") }
                    )
                    FilterChip(
                        selected = outputMode == OutputMode.BOTH,
                        onClick = { onSelectOutputMode(OutputMode.BOTH) },
                        label = { Text("Both") }
                    )
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = "Offline Voice Engine", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = "Status: $voiceStatusText", style = MaterialTheme.typography.bodyMedium)
                if (lastTranscript.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(text = "Heard: \"$lastTranscript\"", style = MaterialTheme.typography.bodySmall)
                }
                if (lastResult.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Result: $lastResult",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = onToggleVoiceService,
                    modifier = Modifier.fillMaxWidth(),
                    colors = if (isVoiceRunning)
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    else ButtonDefaults.buttonColors()
                ) {
                    val label = when {
                        isVoiceRunning -> "Stop Listening"
                        triggerMode == ListenTriggerMode.ON_DEMAND -> "Speak 1 Command Now"
                        else -> "Start Always-On Listening"
                    }
                    Text(label)
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = "App Control & Shortcut", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (isAccessibilityConnected)
                        "Connected — enable 'Voice Control shortcut' here for the floating On-Demand button."
                    else "Off — enable in Accessibility Settings",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = { if (isAccessibilityConnected) onOpenAccessibilitySettings() else showDisclosure = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isAccessibilityConnected) "Accessibility Settings" else "Enable Accessibility Service")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = "Privacy & Safety Firewall: Active", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "100% offline with hardware noise & echo cancellation. Payments, UPI/banking apps, lock screen bypass, passwords, and harmful device actions are permanently blocked.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}
