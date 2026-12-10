package com.voicecontrol.app.accessibility

import android.accessibilityservice.*
import android.content.Intent
import android.graphics.Path
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.voicecontrol.app.safety.SafetyDecision
import com.voicecontrol.app.safety.SafetyFirewall
import com.voicecontrol.app.ui.QuickListenActivity
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class VoiceAccessibilityService : AccessibilityService() {

    @Inject lateinit var safetyFirewall: SafetyFirewall
    @Inject lateinit var bridge: AccessibilityBridge

    private var buttonCallback: AccessibilityButtonController.AccessibilityButtonCallback? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        bridge.attach(this)
        val callback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
            override fun onClicked(controller: AccessibilityButtonController?) {
                val intent = Intent(this@VoiceAccessibilityService, QuickListenActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
                startActivity(intent)
            }
        }
        buttonCallback = callback
        accessibilityButtonController.registerAccessibilityButtonCallback(callback)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        unregisterShortcut()
        bridge.detach()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        unregisterShortcut()
        bridge.detach()
        super.onDestroy()
    }

    private fun unregisterShortcut() {
        buttonCallback?.let { runCatching { accessibilityButtonController.unregisterAccessibilityButtonCallback(it) } }
        buttonCallback = null
    }

    fun performNavigation(globalAction: Int): ActionResult {
        if (safetyFirewall.isDeviceLocked()) return ActionResult.Blocked("Phone is locked. Please unlock it manually.")
        return if (performGlobalAction(globalAction)) ActionResult.Success("Done") else ActionResult.Failed("Navigation failed.")
    }

    fun clickMatchingText(query: String, confirmed: Boolean = false): ActionResult {
        val root = rootInActiveWindow ?: return ActionResult.Failed("Cannot read current screen.")
        val pkg = root.packageName?.toString()
        if (!safetyFirewall.isScreenSafeToRead(pkg)) return ActionResult.Blocked("Blocked on lock screen or protected app.")

        val match = UiTreeParser.parse(root).let { items ->
            items.firstOrNull { it.label.equals(query, ignoreCase = true) }
                ?: items.firstOrNull { it.label.contains(query, ignoreCase = true) }
        } ?: return ActionResult.Failed("Could not find '$query' on screen.")

        when (val decision = safetyFirewall.evaluateAction(pkg, match.label, match.node.isPassword)) {
            is SafetyDecision.Block -> return ActionResult.Blocked(decision.reason)
            is SafetyDecision.RequireConfirmation -> if (!confirmed) return ActionResult.NeedsConfirmation(decision.reason)
            SafetyDecision.Allow -> Unit
        }

        var current: AccessibilityNodeInfo? = match.node
        while (current != null) {
            if (current.isClickable) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return ActionResult.Success("Tapped ${match.label}")
                break
            }
            current = current.parent
        }

        val tapped = dispatchTap(match.bounds.centerX().toFloat(), match.bounds.centerY().toFloat())
        return if (tapped) ActionResult.Success("Tapped ${match.label}") else ActionResult.Failed("Could not tap '${match.label}'.")
    }

    fun inputText(text: String, targetLabel: String? = null, confirmed: Boolean = false): ActionResult {
        val root = rootInActiveWindow ?: return ActionResult.Failed("Cannot read current screen.")
        val pkg = root.packageName?.toString()
        if (!safetyFirewall.isScreenSafeToRead(pkg)) return ActionResult.Blocked("Typing is blocked on lock screen or protected apps.")

        val items = UiTreeParser.parse(root)
        val targetNode = if (!targetLabel.isNullOrBlank()) {
            items.firstOrNull { it.isEditable && it.label.contains(targetLabel, ignoreCase = true) }?.node
        } else {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable && !it.isPassword }
                ?: items.firstOrNull { it.isEditable }?.node
        } ?: return ActionResult.Failed("No editable text box found on screen.")

        val label = targetLabel ?: targetNode.hintText?.toString() ?: "text field"
        when (val decision = safetyFirewall.evaluateAction(pkg, label, targetNode.isPassword)) {
            is SafetyDecision.Block -> return ActionResult.Blocked(decision.reason)
            is SafetyDecision.RequireConfirmation -> if (!confirmed) return ActionResult.NeedsConfirmation(decision.reason)
            SafetyDecision.Allow -> Unit
        }

        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            ActionResult.Success("Typed text")
        } else {
            ActionResult.Failed("Could not type into field.")
        }
    }

    fun scrollScreen(scrollDown: Boolean): ActionResult {
        val root = rootInActiveWindow ?: return ActionResult.Failed("Cannot read current screen.")
        val pkg = root.packageName?.toString()
        if (!safetyFirewall.isScreenSafeToRead(pkg)) return ActionResult.Blocked("Scrolling is blocked on lock screen or protected apps.")

        val scrollable = UiTreeParser.parse(root).firstOrNull { it.isScrollable }?.node
        if (scrollable != null) {
            val action = if (scrollDown) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (scrollable.performAction(action)) return ActionResult.Success(if (scrollDown) "Scrolled down" else "Scrolled up")
        }
        return ActionResult.Failed("Nothing scrollable found on this screen.")
    }

    private fun dispatchTap(x: Float, y: Float): Boolean {
        if (x <= 0f || y <= 0f) return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 100L))
            .build()
        return dispatchGesture(gesture, null, null)
    }
}
