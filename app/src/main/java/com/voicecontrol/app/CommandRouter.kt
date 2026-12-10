package com.voicecontrol.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.delay
import kotlin.math.max

sealed interface ExecResult {
    data class Success(val message: String) : ExecResult
    data class Confirm(val reason: String, val command: String) : ExecResult
    data class Blocked(val reason: String) : ExecResult
    data class Failed(val reason: String) : ExecResult
}

object CommandRouter {
    private val appCache = LinkedHashMap<String, String>()

    private val aliases = mapOf(
        "you to" to "youtube", "you too" to "youtube", "you tube" to "youtube",
        "whats up" to "whatsapp", "what's up" to "whatsapp", "what app" to "whatsapp",
        "insta" to "instagram", "g mail" to "gmail", "setting" to "settings",
        "calender" to "calendar", "camra" to "camera", "crome" to "chrome"
    )

    suspend fun run(context: Context, raw: String, confirmed: Boolean = false): ExecResult {
        val clean = stripPrefixes(raw)
        if (clean.isEmpty()) return ExecResult.Failed("Empty command.")
        if (SafetyFirewall.isDeviceLocked(context)) {
            return ExecResult.Blocked("Phone is locked. Unlock it manually first.")
        }

        val chain = clean.split(Regex("\\s+(?:and then|and)\\s+", RegexOption.IGNORE_CASE), limit = 2)
        if (chain.size == 2 && chain[0].lowercase().startsWith("open ")) {
            val first = executeSingle(context, chain[0], confirmed)
            if (first !is ExecResult.Success) return first
            delay(1150L)
            val second = executeSingle(context, chain[1], confirmed)
            return if (second is ExecResult.Success) {
                ExecResult.Success("${first.message} →${second.message}")
            } else second
        }
        return executeSingle(context, clean, confirmed)
    }

    private suspend fun executeSingle(context: Context, cmd: String, confirmed: Boolean): ExecResult {
        val lower = cmd.lowercase()
        val a11y = VoiceAccessibility.instance

        when {
            lower == "back" || lower == "go back" ->
                return a11y?.globalAction(AccessibilityService.GLOBAL_ACTION_BACK) ?: noA11y()
            lower == "home" || lower == "go home" || lower == "home screen" ->
                return a11y?.globalAction(AccessibilityService.GLOBAL_ACTION_HOME) ?: noA11y()
            lower == "recents" || lower == "recent apps" ->
                return a11y?.globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) ?: noA11y()
            lower == "notifications" || lower == "open notifications" ->
                return a11y?.globalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) ?: noA11y()
            lower.contains("scroll down") || lower.contains("swipe down") ->
                return a11y?.scroll(down = true) ?: noA11y()
            lower.contains("scroll up") || lower.contains("swipe up") ->
                return a11y?.scroll(down = false) ?: noA11y()
            lower.contains("volume up") || lower.contains("increase volume") ->
                return adjustVolume(context, AudioManager.ADJUST_RAISE, "Volume up")
            lower.contains("volume down") || lower.contains("decrease volume") ->
                return adjustVolume(context, AudioManager.ADJUST_LOWER, "Volume down")
        }

        afterKeyword(cmd, listOf("open ", "launch ", "start "))?.let { target ->
            val (label, pkg) = findApp(context, target)
                ?: return ExecResult.Failed("App '$target' not found.")
            when (val dec = SafetyFirewall.evaluate(context, pkg, "open $label")) {
                is Decision.Block -> return ExecResult.Blocked(dec.reason)
                is Decision.Confirm -> if (!confirmed) return ExecResult.Confirm(dec.reason, cmd)
                Decision.Allow -> Unit
            }
            val launch = context.packageManager.getLaunchIntentForPackage(pkg)
                ?: return ExecResult.Failed("Cannot open $label.")
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            return ExecResult.Success("Opened $label")
        }

        afterKeyword(cmd, listOf("search for ", "search "))?.let { query ->
            return a11y?.searchFor(query, confirmed) ?: noA11y()
        }

        afterKeyword(cmd, listOf("type ", "write "))?.let { text ->
            return a11y?.typeText(text, submitSearch = false, confirmed = confirmed) ?: noA11y()
        }

        afterKeyword(cmd, listOf("tap ", "click ", "press "))?.let { label ->
            return a11y?.clickText(label, confirmed) ?: noA11y()
        }

        return ExecResult.Failed("Unknown command: '$cmd'")
    }

    private fun noA11y() = ExecResult.Failed("Enable Accessibility Service first.")

    private fun adjustVolume(context: Context, dir: Int, label: String): ExecResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
        return ExecResult.Success(label)
    }

    private fun stripPrefixes(raw: String): String {
        var text = raw.trim().replace(Regex("\\s+"), " ")
        val wake = AppPrefs.state.value.wakeName.trim().lowercase()
        val prefixes = buildList {
            if (wake.isNotEmpty()) add(wake)
            addAll(listOf("hey", "ok", "okay", "please"))
        }
        var changed = true
        while (changed) {
            changed = false
            val low = text.lowercase()
            for (p in prefixes) {
                if (low.startsWith("$p ")) {
                    text = text.substring(p.length).trim()
                    changed = true
                    break
                }
            }
        }
        return text
    }

    private fun afterKeyword(text: String, keywords: List<String>): String? {
        val low = text.lowercase()
        for (kw in keywords) {
            val idx = low.indexOf(kw)
            if (idx >= 0) {
                val rest = text.substring(idx + kw.length).trim()
                if (rest.isNotEmpty()) return rest
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun findApp(context: Context, spoken: String): Pair<String, String>? {
        val clean = spoken.trim().lowercase().replace(Regex("[^a-z0-9\\s']"), "")
        val query = aliases[clean] ?: clean
        val compact = query.replace(" ", "")
        if (compact.isEmpty()) return null

        synchronized(appCache) {
            if (appCache.isEmpty()) {
                val pm = context.packageManager
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
                } else pm.queryIntentActivities(intent, 0)
                for (ri in list) {
                    val name = ri.loadLabel(pm).toString().trim().lowercase()
                    val pkg = ri.activityInfo.packageName
                    if (name.isNotEmpty() && pkg != context.packageName) appCache[name] = pkg
                }
            }
            appCache[query]?.let { return query to it }
            appCache.entries.firstOrNull { it.key.replace(" ", "") == compact }?.let { return it.key to it.value }
            appCache.entries.firstOrNull { it.key.startsWith(query) }?.let { return it.key to it.value }
            appCache.entries.firstOrNull { it.key.contains(query) }?.let { return it.key to it.value }

            var best: Map.Entry<String, String>? = null
            var bestScore = 0.0
            for (e in appCache.entries) {
                val target = e.key.replace(" ", "")
                val score = 1.0 - (levenshtein(compact, target).toDouble() / max(compact.length, target.length))
                if (score > bestScore) { bestScore = score; best = e }
            }
            return if (best != null && bestScore >= 0.62) best.key to best.value else null
        }
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]; dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }
}
