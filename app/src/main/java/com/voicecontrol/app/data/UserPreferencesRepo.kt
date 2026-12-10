package com.voicecontrol.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore by preferencesDataStore(name = "voice_control_prefs")

enum class OutputMode { VOICE, TEXT, BOTH }

enum class ListenTriggerMode { ALWAYS_ON, ON_DEMAND }

data class AssistantConfig(
    val name: String,
    val isNameConfigured: Boolean,
    val wakeThreshold: Float,
    val outputMode: OutputMode,
    val triggerMode: ListenTriggerMode
)

@Singleton
class UserPreferencesRepo @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val ASSISTANT_NAME = stringPreferencesKey("assistant_name")
        val IS_NAME_CONFIGURED = booleanPreferencesKey("is_name_configured")
        val WAKE_THRESHOLD = floatPreferencesKey("wake_threshold")
        val OUTPUT_MODE = stringPreferencesKey("output_mode")
        val TRIGGER_MODE = stringPreferencesKey("trigger_mode")
    }

    val assistantConfig: Flow<AssistantConfig> = context.dataStore.data.map { prefs ->
        val output = prefs[Keys.OUTPUT_MODE]?.let {
            runCatching { OutputMode.valueOf(it) }.getOrNull()
        } ?: OutputMode.BOTH

        val trigger = prefs[Keys.TRIGGER_MODE]?.let {
            runCatching { ListenTriggerMode.valueOf(it) }.getOrNull()
        } ?: ListenTriggerMode.ALWAYS_ON

        AssistantConfig(
            name = prefs[Keys.ASSISTANT_NAME] ?: "",
            isNameConfigured = prefs[Keys.IS_NAME_CONFIGURED] ?: false,
            wakeThreshold = prefs[Keys.WAKE_THRESHOLD] ?: 0.25f,
            outputMode = output,
            triggerMode = trigger
        )
    }

    suspend fun setAssistantName(name: String) {
        val cleaned = name.trim().replace(Regex("\\s+"), " ")
        if (cleaned.length < 2) return
        context.dataStore.edit { prefs ->
            prefs[Keys.ASSISTANT_NAME] = cleaned
            prefs[Keys.IS_NAME_CONFIGURED] = true
        }
    }

    suspend fun setOutputMode(mode: OutputMode) {
        context.dataStore.edit { prefs ->
            prefs[Keys.OUTPUT_MODE] = mode.name
        }
    }

    suspend fun setTriggerMode(mode: ListenTriggerMode) {
        context.dataStore.edit { prefs ->
            prefs[Keys.TRIGGER_MODE] = mode.name
        }
    }
}
