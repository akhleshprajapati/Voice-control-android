package com.voicecontrol.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class OutputMode { VOICE, TEXT, BOTH }

data class PrefsState(
    val wakeName: String = "",
    val isNameSet: Boolean = false,
    val outputMode: OutputMode = OutputMode.BOTH,
    val wakeAlwaysOn: Boolean = true,
    val orbAlwaysOn: Boolean = true
)

object AppPrefs {
    private const val PREFS_NAME = "voice_control_prefs"
    private val _state = MutableStateFlow(PrefsState())
    val state: StateFlow<PrefsState> = _state.asStateFlow()

    fun init(context: Context): PrefsState {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val loaded = PrefsState(
            wakeName = sp.getString("wake_name", "") ?: "",
            isNameSet = sp.getBoolean("is_name_set", false),
            outputMode = sp.getString("output_mode", null)
                ?.let { runCatching { OutputMode.valueOf(it) }.getOrNull() }
                ?: OutputMode.BOTH,
            wakeAlwaysOn = sp.getBoolean("wake_always_on", true),
            orbAlwaysOn = sp.getBoolean("orb_always_on", true)
        )
        _state.value = loaded
        return loaded
    }

    fun setWakeName(context: Context, name: String) {
        val clean = name.trim().replace(Regex("\\s+"), " ")
        if (clean.length < 2) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("wake_name", clean)
            .putBoolean("is_name_set", true)
            .apply()
        _state.value = _state.value.copy(wakeName = clean, isNameSet = true)
    }

    fun setOutputMode(context: Context, mode: OutputMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("output_mode", mode.name)
            .apply()
        _state.value = _state.value.copy(outputMode = mode)
    }

    fun setTriggers(context: Context, wakeOn: Boolean, orbOn: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("wake_always_on", wakeOn)
            .putBoolean("orb_always_on", orbOn)
            .apply()
        _state.value = _state.value.copy(wakeAlwaysOn = wakeOn, orbAlwaysOn = orbOn)
    }
}

object EngineState {
    val isServiceRunning = MutableStateFlow(false)
    val isCapturingCommand = MutableStateFlow(false)
    val isAccessibilityOn = MutableStateFlow(false)
    val statusText = MutableStateFlow("Idle")
    val liveTranscript = MutableStateFlow("")
    val lastResult = MutableStateFlow("")
}
