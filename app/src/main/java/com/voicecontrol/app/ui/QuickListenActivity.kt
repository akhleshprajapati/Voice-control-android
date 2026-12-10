package com.voicecontrol.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import com.voicecontrol.app.audio.VoiceForegroundService

class QuickListenActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (hasMic) {
            val intent = Intent(this, VoiceForegroundService::class.java).apply {
                action = VoiceForegroundService.ACTION_LISTEN_ONCE
            }
            ContextCompat.startForegroundService(this, intent)
        } else {
            Toast.makeText(
                this,
                "Open Voice Control once to allow microphone permission.",
                Toast.LENGTH_SHORT
            ).show()
        }

        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
