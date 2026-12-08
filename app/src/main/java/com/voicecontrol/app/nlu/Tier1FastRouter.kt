package com.voicecontrol.app.nlu

import android.accessibilityservice.AccessibilityService
import com.voicecontrol.app.accessibility.AccessibilityBridge
import com.voicecontrol.app.accessibility.ActionResult
import com.voicecontrol.app.data.InstalledAppIndex
import com.voicecontrol.app.safety.SafetyDecision
import com.voicecontrol.app.safety.SafetyFirewall
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class Tier1FastRouter @Inject constructor(
    private val appIndex: InstalledAppIndex,
    private val bridge: AccessibilityBridge,
    private val safetyFirewall: SafetyFirewall
) {

    fun execute(rawCommand: String, confirmed: Boolean = false): ActionResult {
        val text = rawCommand.trim()
        if (text.isEmpty()) return ActionResult.Failed("Empty command.")

        if (safetyFirewall.isDeviceLocked()) {
            return ActionResult.Blocked("Phone is locked. Please unlock it manually.")
        }

        val lower = text.lowercase()

        // 1. System Navigation (< 10 ms)
        when (lower) {
            "back", "go back" -> return bridge.navigate(AccessibilityService.GLOBAL_ACTION_BACK)
            "home", "go home", "home screen" -> return bridge.navigate(AccessibilityService.GLOBAL_ACTION_HOME)
            "recents", "recent apps", "switch app" -> return bridge.navigate(AccessibilityService.GLOBAL_ACTION_RECENTS)
            "notifications", "open notifications" -> return bridge.navigate(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            "scroll down", "swipe down" -> return bridge.scroll(down = true)
            "scroll up", "swipe up" -> return bridge.scroll(down = false)
        }

        // 2. Open / Launch any installed app (blocks payment & banking apps)
        if (lower.startsWith("open ") || lower.startsWith("launch ")) {
            val appName = text.substringAfter(" ").trim()
            val pkg = appIndex.findPackage(appName)
                ?: return ActionResult.Failed("App '$appName' is not installed.")

            when (val decision = safetyFirewall.evaluateAction(pkg, "open $appName", isPasswordField = false)) {
                is SafetyDecision.Block -> return ActionResult.Blocked(decision.reason)
                is SafetyDecision.RequireConfirmation -> {
                    if (!confirmed) return ActionResult.NeedsConfirmation(decision.reason)
                }
                SafetyDecision.Allow -> Unit
            }

            return if (appIndex.launchApp(pkg)) {
                ActionResult.Success("Opened $appName")
            } else {
                ActionResult.Failed("Could not open $appName.")
            }
        }

        // 3. Type into the active text box
        if (lower.startsWith("type ") || lower.startsWith("write ")) {
            val content = text.substringAfter(" ").trim()
            if (content.isEmpty()) return ActionResult.Failed("Nothing to type.")
            return bridge.typeText(content, confirmed = confirmed)
        }

        // 4. Tap / Click any visible button or label on screen
        if (lower.startsWith("tap ") || lower.startsWith("click ") || lower.startsWith("press ")) {
            val target = text.substringAfter(" ").trim()
            if (target.isEmpty()) return ActionResult.Failed("No button name given.")
            return bridge.clickByText(target, confirmed = confirmed)
        }

        return ActionResult.Failed("Command not recognized by fast router: '$text'")
    }
}
