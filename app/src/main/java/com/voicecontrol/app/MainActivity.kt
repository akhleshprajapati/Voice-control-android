package com.voicecontrol.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

private val ObsidianBg = Color(0xFF0A0D16)
private val CardBg = Color(0xFF141929)
private val SetupCardBg = Color(0xFF1D1736)
private val VioletAccent = Color(0xFF7C4DFF)
private val MintAccent = Color(0xFF00E676)
private val CardBorder = Color(0xFF2B324D)
private val TextMuted = Color(0xFFA0A8C2)

private val FocusDarkScheme = darkColorScheme(
    primary = VioletAccent,
    onPrimary = Color.White,
    secondary = MintAccent,
    onSecondary = Color(0xFF051B0F),
    background = ObsidianBg,
    onBackground = Color.White,
    surface = ObsidianBg,
    onSurface = Color.White,
    surfaceVariant = CardBg,
    onSurfaceVariant = TextMuted,
    outline = CardBorder
)

class MainActivity : ComponentActivity() {
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.parseColor("#0A0D16")
        window.navigationBarColor = android.graphics.Color.parseColor("#0A0D16")
        AppPrefs.init(this)
        setContent {
            MaterialTheme(colorScheme = FocusDarkScheme) {
                Surface(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), color = ObsidianBg) {
                    DashboardScreen()
                }
            }
        }
    }
}

private fun sendEngineAction(context: Context, action: String) {
    val intent = Intent(context, VoiceEngineService::class.java).setAction(action)
    if (action == VoiceEngineService.ACTION_STOP) {
        context.startService(intent)
    } else {
        ContextCompat.startForegroundService(context, intent)
    }
}

private fun hasPerm(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun isAccessibilityEnabled(context: Context): Boolean {
    val expected = ComponentName(context, VoiceAccessibility::class.java).flattenToString()
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ) ?: return false
    val splitter = TextUtils.SimpleStringSplitter(':')
    splitter.setString(enabled)
    while (splitter.hasNext()) {
        if (splitter.next().equals(expected, ignoreCase = true)) return true
    }
    return false
}

@Composable
private fun DashboardScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val prefs by AppPrefs.state.collectAsState()
    val running by EngineState.isServiceRunning.collectAsState()
    val status by EngineState.statusText.collectAsState()
    val transcript by EngineState.liveTranscript.collectAsState()
    val lastResult by EngineState.lastResult.collectAsState()

    var hasMic by remember { mutableStateOf(hasPerm(context, Manifest.permission.RECORD_AUDIO)) }
    var hasContacts by remember { mutableStateOf(hasPerm(context, Manifest.permission.READ_CONTACTS)) }
    var hasCall by remember { mutableStateOf(hasPerm(context, Manifest.permission.CALL_PHONE)) }
    var hasOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasA11y by remember { mutableStateOf(isAccessibilityEnabled(context)) }
    var editingName by remember { mutableStateOf(!prefs.isNameSet) }
    var nameInput by remember(prefs.wakeName) { mutableStateOf(prefs.wakeName) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { res ->
        hasMic = res[Manifest.permission.RECORD_AUDIO] == true || hasPerm(context, Manifest.permission.RECORD_AUDIO)
        hasContacts = res[Manifest.permission.READ_CONTACTS] == true || hasPerm(context, Manifest.permission.READ_CONTACTS)
        hasCall = res[Manifest.permission.CALL_PHONE] == true || hasPerm(context, Manifest.permission.CALL_PHONE)
        if (hasMic && AppPrefs.state.value.isNameSet) {
            sendEngineAction(context, VoiceEngineService.ACTION_START)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMic = hasPerm(context, Manifest.permission.RECORD_AUDIO)
                hasContacts = hasPerm(context, Manifest.permission.READ_CONTACTS)
                hasCall = hasPerm(context, Manifest.permission.CALL_PHONE)
                hasOverlay = Settings.canDrawOverlays(context)
                hasA11y = isAccessibilityEnabled(context)
                EngineState.isAccessibilityOn.value = hasA11y
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val cardShape = RoundedCornerShape(18.dp)

    Column(
        modifier = Modifier
            .fillMaxSize().statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Voice Control", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                if (running) "● ACTIVE" else "○ STANDBY",
                color = if (running) MintAccent else TextMuted,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
        }

        if (!hasMic || !hasContacts || !hasCall || !hasOverlay || !hasA11y) {
            Card(
                shape = cardShape,
                colors = CardDefaults.cardColors(containerColor = SetupCardBg),
                border = BorderStroke(1.dp, VioletAccent)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Setup Permissions", fontWeight = FontWeight.SemiBold, color = MintAccent)
                    if (!hasMic) {
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = VioletAccent),
                            onClick = {
                                val req = buildList {
                                    add(Manifest.permission.RECORD_AUDIO)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }.toTypedArray()
                                permLauncher.launch(req)
                            }
                        ) { Text("Grant Microphone") }
                    }
                    if (!hasContacts || !hasCall) {
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = VioletAccent),
                            onClick = {
                                permLauncher.launch(
                                    arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
                                )
                            }
                        ) { Text("Grant Contacts & Phone") }
                    }
                    if (!hasOverlay) {
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = VioletAccent),
                            onClick = {
                                val uri = Uri.parse("package:${context.packageName}")
                                context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
                            }
                        ) { Text("Allow Floating Overlay") }
                    }
                    if (!hasA11y) {
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = VioletAccent),
                            onClick = {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        ) { Text("Enable Accessibility Service") }
                    }
                }
            }
        }

        Card(
            shape = cardShape,
            colors = CardDefaults.cardColors(containerColor = CardBg),
            border = BorderStroke(1.dp, CardBorder)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Calling Name", fontWeight = FontWeight.SemiBold, color = MintAccent)
                if (editingName || !prefs.isNameSet) {
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("Enter wake name (e.g. Nova)") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = VioletAccent,
                            unfocusedBorderColor = CardBorder,
                            focusedLabelColor = MintAccent,
                            cursorColor = MintAccent
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled = nameInput.trim().length >= 2,
                        colors = ButtonDefaults.buttonColors(containerColor = VioletAccent),
                        onClick = {
                            AppPrefs.setWakeName(context, nameInput)
                            editingName = false
                            if (hasMic) sendEngineAction(context, VoiceEngineService.ACTION_START)
                        }
                    ) { Text("Save Name") }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Active name: \"${prefs.wakeName}\"", style = MaterialTheme.typography.bodyLarge)
                        OutlinedButton(
                            border = BorderStroke(1.dp, VioletAccent),
                            onClick = { editingName = true }
                        ) { Text("Change Name", color = Color.White) }
                    }
                }
            }
        }

        Card(
            shape = cardShape,
            colors = CardDefaults.cardColors(containerColor = CardBg),
            border = BorderStroke(1.dp, CardBorder)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Triggers (2 Always-On + 1 Shortcut)", fontWeight = FontWeight.SemiBold, color = MintAccent)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("1. Wake Name Always-On")
                    Switch(
                        checked = prefs.wakeAlwaysOn,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = VioletAccent,
                            uncheckedThumbColor = TextMuted,
                            uncheckedTrackColor = ObsidianBg
                        ),
                        onCheckedChange = { on ->
                            AppPrefs.setTriggers(context, on, prefs.orbAlwaysOn)
                            if (hasMic) sendEngineAction(context, VoiceEngineService.ACTION_REFRESH)
                        }
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("2. Floating Orb Always-On")
                    Switch(
                        checked = prefs.orbAlwaysOn,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = VioletAccent,
                            uncheckedThumbColor = TextMuted,
                            uncheckedTrackColor = ObsidianBg
                        ),
                        onCheckedChange = { on ->
                            if (on && !hasOverlay) {
                                val uri = Uri.parse("package:${context.packageName}")
                                context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
                            } else {
                                AppPrefs.setTriggers(context, prefs.wakeAlwaysOn, on)
                                if (hasMic) sendEngineAction(context, VoiceEngineService.ACTION_REFRESH)
                            }
                        }
                    )
                }
                Text(
                    "3. Accessibility Shortcut: ${if (hasA11y) "Ready (tap system Accessibility button for 1 task)" else "Enable Accessibility above"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted
                )
            }
        }

        Card(
            shape = cardShape,
            colors = CardDefaults.cardColors(containerColor = CardBg),
            border = BorderStroke(1.dp, CardBorder)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Output Mode", fontWeight = FontWeight.SemiBold, color = MintAccent)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutputMode.entries.forEach { mode ->
                        FilterChip(
                            selected = prefs.outputMode == mode,
                            onClick = { AppPrefs.setOutputMode(context, mode) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = VioletAccent,
                                selectedLabelColor = Color.White,
                                containerColor = ObsidianBg,
                                labelColor = TextMuted
                            ),
                            label = { Text(mode.name) }
                        )
                    }
                }
            }
        }

        Card(
            shape = cardShape,
            colors = CardDefaults.cardColors(containerColor = CardBg),
            border = BorderStroke(1.dp, CardBorder)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Status: $status", fontWeight = FontWeight.SemiBold, color = MintAccent)
                if (transcript.isNotEmpty()) Text("Heard: $transcript")
                if (lastResult.isNotEmpty()) Text("Result: $lastResult", color = TextMuted)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = hasMic && prefs.isNameSet,
                        colors = ButtonDefaults.buttonColors(containerColor = VioletAccent),
                        onClick = {
                            val act = if (running) VoiceEngineService.ACTION_STOP else VoiceEngineService.ACTION_START
                            sendEngineAction(context, act)
                        }
                    ) { Text(if (running) "Stop" else "Start") }

                    OutlinedButton(
                        enabled = hasMic,
                        border = BorderStroke(1.dp, MintAccent),
                        onClick = { sendEngineAction(context, VoiceEngineService.ACTION_LISTEN_ONCE) }
                    ) { Text("Speak 1 Task", color = MintAccent) }
                }
            }
        }
    }
}
