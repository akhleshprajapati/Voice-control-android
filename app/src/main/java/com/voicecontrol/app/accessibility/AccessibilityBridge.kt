package com.voicecontrol.app.accessibility

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ActionResult {
    data class Success(val message: String) : ActionResult
    data class NeedsConfirmation(val reason: String) : ActionResult
    data class Blocked(val reason: String) : ActionResult
    data class Failed(val reason: String) : ActionResult
}

@Singleton
class AccessibilityBridge @Inject constructor() {

    private var service: VoiceAccessibilityService? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    fun attach(service: VoiceAccessibilityService) {
        this.service = service
        _isConnected.value = true
    }

    fun detach() {
        this.service = null
        _isConnected.value = false
    }

    fun clickByText(query: String, confirmed: Boolean = false): ActionResult {
        val active = service ?: return ActionResult.Failed("Accessibility service is not enabled.")
        return active.clickMatchingText(query, confirmed)
    }

    fun typeText(text: String, targetLabel: String? = null, confirmed: Boolean = false): ActionResult {
        val active = service ?: return ActionResult.Failed("Accessibility service is not enabled.")
        return active.inputText(text, targetLabel, confirmed)
    }

    fun scroll(down: Boolean): ActionResult {
        val active = service ?: return ActionResult.Failed("Accessibility service is not enabled.")
        return active.scrollScreen(down)
    }

    fun navigate(globalAction: Int): ActionResult {
        val active = service ?: return ActionResult.Failed("Accessibility service is not enabled.")
        return active.performNavigation(globalAction)
    }
}
