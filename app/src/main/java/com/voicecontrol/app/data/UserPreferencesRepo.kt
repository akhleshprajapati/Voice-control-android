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

data class AssistantConfig(
    val name: String,
    val isNameConfigured: Boolean,
    val wakeThreshold: Float
)

@Singleton
class UserPreferencesRepo @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val ASSISTANT_NAME = stringPreferencesKey("assistant_name")
        val IS_NAME_CONFIGURED = booleanPreferencesKey("is_name_configured")
        val WAKE_THRESHOLD = floatPreferencesKey("wake_threshold")
    }

    val assistantConfig: Flow<AssistantConfig> = context.dataStore.data.map { prefs ->
        AssistantConfig(
            name = prefs[Keys.ASSISTANT_NAME] ?: "",
            isNameConfigured = prefs[Keys.IS_NAME_CONFIGURED] ?: false,
            wakeThreshold = prefs[Keys.WAKE_THRESHOLD] ?: 0.25f
        )
    }

    val assistantName: Flow<String> = assistantConfig.map { it.name }

    val wakeThreshold: Flow<Float> = assistantConfig.map { it.wakeThreshold }

    suspend fun setAssistantName(name: String) {
        val cleaned = name.trim().replace(Regex("\\s+"), " ")
        if (cleaned.length < 2) return
        context.dataStore.edit { prefs ->
            prefs[Keys.ASSISTANT_NAME] = cleaned
            prefs[Keys.IS_NAME_CONFIGURED] = true
        }
    }

    suspend fun setWakeThreshold(threshold: Float) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WAKE_THRESHOLD] = threshold.coerceIn(0.10f, 0.90f)
        }
    }
}
