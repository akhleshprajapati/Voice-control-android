package com.voicecontrol.app.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class VoiceServiceState @Inject constructor() {
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _statusText = MutableStateFlow("Stopped")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _lastTranscript = MutableStateFlow("")
    val lastTranscript: StateFlow<String> = _lastTranscript.asStateFlow()

    private val _lastResult = MutableStateFlow("")
    val lastResult: StateFlow<String> = _lastResult.asStateFlow()

    fun setRunning(running: Boolean) {
        _isRunning.value = running
    }

    fun setStatus(status: String) {
        _statusText.value = status
    }

    fun setTranscript(transcript: String) {
        _lastTranscript.value = transcript
    }

    fun setResult(result: String) {
        _lastResult.value = result
    }
}
