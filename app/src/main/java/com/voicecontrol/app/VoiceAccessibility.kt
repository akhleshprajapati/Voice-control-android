package com.voicecontrol.app

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlin.math.abs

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

    fun clickText(query: String, confirmed: Boolean = false, skipEditable: Boolean = false): ExecResult {
        val root = rootInActiveWindow ?: return ExecResult.Failed("Cannot read screen.")
        val pkg = root.packageName?.toString()
        if (SafetyFirewall.isProtectedPackage(pkg)) return ExecResult.Blocked("Protected app.")

        val nodes = collectNodes(root).filter { (!skipEditable || !it.isEditable) && nodeLabel(it).isNotEmpty() }
        val target = nodes.firstOrNull { nodeLabel(it).equals(query, ignoreCase = true) }
            ?: nodes.firstOrNull { nodeLabel(it).contains(query, ignoreCase = true) }
            ?: nodes.map { it to ContactHelper.matchScore(query, nodeLabel(it)) }
                .filter { it.second >= 0.82 }
                .maxByOrNull { it.second }?.first
            ?: return ExecResult.Failed("Could not find '$query'.")

        val label = nodeLabel(target).ifEmpty { query }
        when (val dec = SafetyFirewall.evaluate(this, pkg, label, target.isPassword)) {
            is Decision.Block -> return ExecResult.Blocked(dec.reason)
            is Decision.Confirm -> if (!confirmed) return ExecResult.Confirm(dec.reason, "tap $query")
            Decision.Allow -> Unit
        }

        return if (clickNodeOrBounds(target)) {
            ExecResult.Success("Tapped $label")
        } else ExecResult.Failed("Could not tap '$label'.")
    }

    suspend fun searchFor(query: String, confirmed: Boolean = false): ExecResult {
        val root = rootInActiveWindow ?: return ExecResult.Failed("Cannot read screen.")
        if (collectNodes(root).none { it.isEditable }) {
            clickText("search", confirmed = true, skipEditable = true)
            delay(500L)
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
        if (submitSearch && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return ExecResult.Success(if (submitSearch) "Searched '$text'" else "Typed '$text'")
    }

    suspend fun searchAndPlay(query: String): ExecResult {
        val searched = searchFor(query, confirmed = true)
        if (searched !is ExecResult.Success) return searched
        delay(1300L)
        val played = playResult(0)
        return if (played is ExecResult.Success) {
            ExecResult.Success("Playing $query")
        } else searched
    }

    fun playResult(index: Int = 0): ExecResult {
        val root = rootInActiveWindow ?: return ExecResult.Failed("Cannot read screen.")
        val pkg = root.packageName?.toString()
        if (SafetyFirewall.isProtectedPackage(pkg)) return ExecResult.Blocked("Protected app.")

        val ignoreLabels = setOf(
            "search", "search youtube", "back", "navigate up", "more options",
            "cast", "voice search", "clear query", "home", "shorts",
            "subscriptions", "you", "library", "filters", "all"
        )
        val rawCards = collectNodes(root).filter { node ->
            if (!node.isClickable || node.isEditable) return@filter false
            val rect = Rect().also { node.getBoundsInScreen(it) }
            val label = nodeLabel(node).lowercase()
            rect.top > 230 && rect.height() > 110 && rect.width() > 260 && label !in ignoreLabels
        }

        val distinctRows = ArrayList<AccessibilityNodeInfo>()
        for (node in rawCards) {
            val r = Rect().also { node.getBoundsInScreen(it) }
            val overlaps = distinctRows.any { existing ->
                val er = Rect().also { existing.getBoundsInScreen(it) }
                abs(er.top - r.top) < 60
            }
            if (!overlaps) distinctRows.add(node)
        }

        val target = distinctRows.getOrNull(index)
            ?: return ExecResult.Failed("No playable item #${index + 1} on screen.")
        return if (clickNodeOrBounds(target)) {
            ExecResult.Success("Playing #${index + 1}")
        } else ExecResult.Failed("Could not start playback.")
    }

    suspend fun openChatOrItem(rawTarget: String): ExecResult {
        val clean = rawTarget
            .replace(Regex("\\s+(?:chat|conversation|profile)$", RegexOption.IGNORE_CASE), "")
            .trim()
        if (clean.isEmpty()) return ExecResult.Failed("No chat name given.")

        val resolved = ContactHelper.findPhoneContact(this, clean)?.name ?: clean
        val direct = clickText(resolved, confirmed = true, skipEditable = true)
        if (direct is ExecResult.Success) return ExecResult.Success("Opened $resolved")

        val searched = searchFor(resolved, confirmed = true)
        if (searched !is ExecResult.Success) return ExecResult.Failed("Could not search for '$resolved'.")
        delay(750L)

        val afterSearch = clickText(resolved, confirmed = true, skipEditable = true)
        return if (afterSearch is ExecResult.Success) {
            ExecResult.Success("Opened $resolved")
        } else ExecResult.Failed("Chat '$resolved' not found.")
    }

    suspend fun sendMessage(text: String, confirmed: Boolean): ExecResult {
        val root = rootInActiveWindow ?: return ExecResult.Failed("Cannot read screen.")
        val pkg = root.packageName?.toString()
        when (val dec = SafetyFirewall.evaluate(this, pkg, "send message: $text")) {
            is Decision.Block -> return ExecResult.Blocked(dec.reason)
            is Decision.Confirm -> if (!confirmed) return ExecResult.Confirm(dec.reason, "message $text")
            Decision.Allow -> Unit
        }
        val typed = typeText(text, submitSearch = false, confirmed = true)
        if (typed !is ExecResult.Success) return typed
        delay(300L)
        val sent = clickText("send", confirmed = true, skipEditable = true)
        return if (sent is ExecResult.Success) ExecResult.Success("Sent '$text'") else typed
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

    private fun clickNodeOrBounds(target: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = target
        while (cur != null) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent
        }
        val rect = Rect().also { target.getBoundsInScreen(it) }
        return tapPoint(rect.centerX().toFloat(), rect.centerY().toFloat())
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
