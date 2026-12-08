package com.voicecontrol.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.voicecontrol.app.accessibility.AccessibilityBridge
import com.voicecontrol.app.audio.VoiceForegroundService
import com.voicecontrol.app.audio.VoiceServiceState
import com.voicecontrol.app.data.UserPreferencesRepo
import com.voicecontrol.app.ui.dashboard.HomeDashboardScreen
import com.voicecontrol.app.ui.onboarding.WakeNameSetupScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var prefsRepo: UserPreferencesRepo
    @Inject lateinit var accessibilityBridge: AccessibilityBridge
    @Inject lateinit var voiceServiceState: VoiceServiceState

    private fun startVoiceService() {
        val intent = Intent(this, VoiceForegroundService::class.java).apply {
            action = VoiceForegroundService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopVoiceService() {
        val intent = Intent(this, VoiceForegroundService::class.java).apply {
            action = VoiceForegroundService.ACTION_STOP
        }
        startService(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val config by prefsRepo.assistantConfig.collectAsState(initial = null)
                    val isAccessibilityConnected by accessibilityBridge.isConnected.collectAsState()
                    val isVoiceRunning by voiceServiceState.isRunning.collectAsState()
                    val voiceStatusText by voiceServiceState.statusText.collectAsState()
                    val lastTranscript by voiceServiceState.lastTranscript.collectAsState()
                    val lastResult by voiceServiceState.lastResult.collectAsState()

                    val scope = rememberCoroutineScope()
                    var isEditingName by remember { mutableStateOf(false) }

                    val permissionLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestMultiplePermissions()
                    ) { results ->
                        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
                            ContextCompat.checkSelfPermission(
                                this,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED

                        if (micGranted) {
                            startVoiceService()
                        } else {
                            Toast.makeText(
                                this,
                                "Microphone permission is required for offline voice control.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }

                    when (val current = config) {
                        null -> {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                        else -> {
                            if (!current.isNameConfigured || isEditingName) {
                                WakeNameSetupScreen(
                                    initialName = current.name,
                                    isFirstTime = !current.isNameConfigured,
                                    onSaveName = { newName ->
                                        scope.launch {
                                            prefsRepo.setAssistantName(newName)
                                            isEditingName = false
                                        }
                                    },
                                    onCancel = if (current.isNameConfigured) {
                                        { isEditingName = false }
                                    } else {
                                        null
                                    }
                                )
                            } else {
                                HomeDashboardScreen(
                                    assistantName = current.name,
                                    isAccessibilityConnected = isAccessibilityConnected,
                                    isVoiceRunning = isVoiceRunning,
                                    voiceStatusText = voiceStatusText,
                                    lastTranscript = lastTranscript,
                                    lastResult = lastResult,
                                    onChangeNameClick = { isEditingName = true },
                                    onToggleVoiceService = {
                                        if (isVoiceRunning) {
                                            stopVoiceService()
                                        } else {
                                            val missing = mutableListOf<String>()
                                            if (ContextCompat.checkSelfPermission(
                                                    this,
                                                    Manifest.permission.RECORD_AUDIO
                                                ) != PackageManager.PERMISSION_GRANTED
                                            ) {
                                                missing.add(Manifest.permission.RECORD_AUDIO)
                                            }
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                                ContextCompat.checkSelfPermission(
                                                    this,
                                                    Manifest.permission.POST_NOTIFICATIONS
                                                ) != PackageManager.PERMISSION_GRANTED
                                            ) {
                                                missing.add(Manifest.permission.POST_NOTIFICATIONS)
                                            }

                                            if (missing.isEmpty()) {
                                                startVoiceService()
                                            } else {
                                                permissionLauncher.launch(missing.toTypedArray())
                                            }
                                        }
                                    },
                                    onOpenAccessibilitySettings = {
                                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
