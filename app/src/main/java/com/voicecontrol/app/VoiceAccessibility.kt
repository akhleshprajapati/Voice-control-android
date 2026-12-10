package com.voicecontrol.app

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

class VoiceAccessibility : AccessibilityService() {

    companion object {
        @Volatile var instance: VoiceAccessibility? = null
    }

    private var buttonCallback: AccessibilityButtonController.AccessibilityButtonCallback? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        EngineState.isAccessibilityOn.value = true

        val cb = object : AccessibilityButtonController.AccessibilityButtonCallback() {
            override fun onClicked(controller: AccessibilityButtonController?) {
                val intent = Intent(this@VoiceAccessibility, ShortcutTriggerActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
                startActivity(intent)
            }
        }
        buttonCallback = cb
        accessibilityButtonController.registerAccessibilityButtonCallback(cb)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        buttonCallback?.let { runCatching { accessibilityButtonController.unregisterAccessibilityButtonCallback(it) } }
        buttonCallback = null
        instance = null
        EngineState.isAccessibilityOn.value = false
    }

    fun globalAction(action: Int): ExecResult {
        if (SafetyFirewall.isDeviceLocked(this)) return ExecResult.Blocked("Phone is locked.")
        return if (performGlobalAction(action)) ExecResult.Success("Done") else ExecResult.Failed("Action failed.")
    }

    fun clickText(query: String, confirmed: Boolean = false): ExecResult {
        val root = rootInActiveWindow ?: return ExecResult.Failed("Cannot read screen.")
        val pkg = root.packageName?.toString()
        if (SafetyFirewall.isProtectedPackage(pkg)) return ExecResult.Blocked("Protected app.")

        val nodes = collectNodes(root)
        val target = nodes.firstOrNull { nodeLabel(it).equals(query, ignoreCase = true) }
            ?: nodes.firstOrNull { nodeLabel(it).contains(query, ignoreCase = true) }
            ?: return ExecResult.Failed("Could not find '$query'.")

        val label = nodeLabel(target).ifEmpty { query }
        when (val dec = SafetyFirewall.evaluate(this, pkg, label, target.isPassword)) {
            is Decision.Block -> return ExecResult.Blocked(dec.reason)
            is Decision.Confirm -> if (!confirmed) return ExecResult.Confirm(dec.reason, "tap $query")
            Decision.Allow -> Unit
        }

        var cur: AccessibilityNodeInfo? = target
        while (cur != null) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return ExecResult.Success("Tapped $label")
            }
            cur = cur.parent
        }
        val rect = Rect().also { target.getBoundsInScreen(it) }
        return if (tapPoint(rect.centerX().toFloat(), rect.centerY().toFloat())) {
            ExecResult.Success("Tapped $label")
        } else ExecResult.Failed("Could not tap '$label'.")
    }

    suspend fun searchFor(query: String, confirmed: Boolean = false): ExecResult {
        val root = rootInActiveWindow ?: return ExecResult.Failed("Cannot read screen.")
        if (collectNodes(root).none { it.isEditable }) {
            clickText("search", confirmed = true)
            delay(450L)
        }
        return typeText(query, submitSearch = true, confirmed = confirmed)
    }

    fun typeText(text: String, submitSearch: Boolean, confirmed: Boolean = false): ExecResult {
        val root = rootInActiveWindow ?: return ExecResult.Failed("Cannot read screen.")
        val pkg = root.packageName?.toString()
        if (SafetyFirewall.isProtectedPackage(pkg)) return ExecResult.Blocked("Protected app.")

        val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable && !it.isPassword }
            ?: collectNodes(root).firstOrNull { it.isEditable && !it.isPassword }
            ?: return ExecResult.Failed("No text box found.")

        when (val dec = SafetyFirewall.evaluate(this, pkg, "type $text", field.isPassword)) {
            is Decision.Block -> return ExecResult.Blocked(dec.reason)
            is Decision.Confirm -> if (!confirmed) return ExecResult.Confirm(dec.reason, "type $text")
            Decision.Allow -> Unit
        }

        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return ExecResult.Failed("Could not type text.")
        }
        if (submitSearch) {
            field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return ExecResult.Success(if (submitSearch) "Searched '$text'" else "Typed '$text'")
    }

    fun scroll(down: Boolean): ExecResult {
        val root = rootInActiveWindow ?: return ExecResult.Failed("Cannot read screen.")
        if (SafetyFirewall.isProtectedPackage(root.packageName?.toString())) return ExecResult.Blocked("Protected app.")
        val scroller = collectNodes(root).firstOrNull { it.isScrollable }
            ?: return ExecResult.Failed("Nothing scrollable on screen.")
        val act = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return if (scroller.performAction(act)) {
            ExecResult.Success(if (down) "Scrolled down" else "Scrolled up")
        } else ExecResult.Failed("Scroll failed.")
    }

    private fun collectNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(64)
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || !n.isVisibleToUser) return
            out.add(n)
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return out
    }

    private fun nodeLabel(n: AccessibilityNodeInfo): String =
        (n.text ?: n.contentDescription ?: n.hintText)?.toString()?.trim().orEmpty()

    private fun tapPoint(x: Float, y: Float): Boolean {
        if (x <= 0f || y <= 0f) return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 90L))
            .build()
        return dispatchGesture(gesture, null, null)
    }
}
