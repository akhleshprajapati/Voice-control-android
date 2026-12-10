package com.voicecontrol.app.nlu

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.media.AudioManager
import com.voicecontrol.app.accessibility.AccessibilityBridge
import com.voicecontrol.app.accessibility.ActionResult
import com.voicecontrol.app.data.InstalledAppIndex
import com.voicecontrol.app.safety.SafetyDecision
import com.voicecontrol.app.safety.SafetyFirewall
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class Tier1FastRouter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appIndex: InstalledAppIndex,
    private val bridge: AccessibilityBridge,
    private val safetyFirewall: SafetyFirewall
) {

    fun execute(rawCommand: String, confirmed: Boolean = false, wakeName: String = ""): ActionResult {
        val cleaned = cleanTranscript(rawCommand, wakeName)
        if (cleaned.isEmpty()) return ActionResult.Failed("Empty command.")

        if (safetyFirewall.isDeviceLocked()) {
            return ActionResult.Blocked("Phone is locked. Please unlock it manually.")
        }

        val lower = cleaned.lowercase()

        // 1. System Navigation & Volume (< 10 ms)
        when {
            lower == "back" || lower == "go back" ->
                return bridge.navigate(AccessibilityService.GLOBAL_ACTION_BACK)
            lower == "home" || lower == "go home" || lower == "home screen" ->
                return bridge.navigate(AccessibilityService.GLOBAL_ACTION_HOME)
            lower == "recents" || lower == "recent apps" || lower == "switch app" ->
                return bridge.navigate(AccessibilityService.GLOBAL_ACTION_RECENTS)
            lower == "notifications" || lower == "open notifications" ->
                return bridge.navigate(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            lower.contains("scroll down") || lower.contains("swipe down") ->
                return bridge.scroll(down = true)
            lower.contains("scroll up") || lower.contains("swipe up") ->
                return bridge.scroll(down = false)
            lower.contains("volume up") || lower.contains("increase volume") ->
                return adjustVolume(AudioManager.ADJUST_RAISE, "Volume up")
            lower.contains("volume down") || lower.contains("decrease volume") ->
                return adjustVolume(AudioManager.ADJUST_LOWER, "Volume down")
        }

        // 2. Open / Launch any installed app (works even with filler words before "open")
        val openTarget = extractAfterKeyword(cleaned, listOf("open ", "launch ", "start "))
        if (openTarget != null) {
            val found = appIndex.findPackage(openTarget)
                ?: return ActionResult.Failed("App '$openTarget' not found.")
            val (matchedName, pkg) = found

            when (val decision = safetyFirewall.evaluateAction(pkg, "open $matchedName", isPasswordField = false)) {
                is SafetyDecision.Block -> return ActionResult.Blocked(decision.reason)
                is SafetyDecision.RequireConfirmation -> {
                    if (!confirmed) return ActionResult.NeedsConfirmation(decision.reason)
                }
                SafetyDecision.Allow -> Unit
            }

            return if (appIndex.launchApp(pkg)) {
                ActionResult.Success("Opened $matchedName")
            } else {
                ActionResult.Failed("Could not open $matchedName.")
            }
        }

        // 3. Type into active text box
        val typeContent = extractAfterKeyword(cleaned, listOf("type ", "write "))
        if (typeContent != null) {
            return bridge.typeText(typeContent, confirmed = confirmed)
        }

        // 4. Tap / Click visible UI element
        val tapTarget = extractAfterKeyword(cleaned, listOf("tap ", "click ", "press "))
        if (tapTarget != null) {
            return bridge.clickByText(tapTarget, confirmed = confirmed)
        }

        return ActionResult.Failed("Did not understand: '$cleaned'")
    }

    private fun adjustVolume(direction: Int, label: String): ActionResult {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        return ActionResult.Success(label)
    }

    private fun cleanTranscript(raw: String, wakeName: String): String {
        var text = raw.trim().replace(Regex("\\s+"), " ")
        val prefixes = buildList {
            if (wakeName.isNotBlank()) add(wakeName.trim().lowercase())
            addAll(listOf("listening", "hey", "ok", "okay", "please", "can you"))
        }
        var changed = true
        while (changed) {
            changed = false
            val lower = text.lowercase()
            for (prefix in prefixes) {
                if (lower.startsWith("$prefix ")) {
                    text = text.substring(prefix.length).trim()
                    changed = true
                    break
                }
            }
        }
        return text
    }

    private fun extractAfterKeyword(text: String, keywords: List<String>): String? {
        val lower = text.lowercase()
        for (kw in keywords) {
            val idx = lower.indexOf(kw)
            if (idx >= 0) {
                val target = text.substring(idx + kw.length).trim()
                if (target.isNotEmpty()) return target
            }
        }
        return null
    }
}
