package com.voicecontrol.app.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

@Singleton
class InstalledAppIndex @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val appMap = LinkedHashMap<String, String>()

    // Common offline speech-to-text mishearings mapped to real app names
    private val spokenAliases = mapOf(
        "you to" to "youtube",
        "you too" to "youtube",
        "you tube" to "youtube",
        "u tube" to "youtube",
        "your tube" to "youtube",
        "what's up" to "whatsapp",
        "whats up" to "whatsapp",
        "what app" to "whatsapp",
        "what sap" to "whatsapp",
        "insta" to "instagram",
        "insta gram" to "instagram",
        "g mail" to "gmail",
        "spot if i" to "spotify",
        "playstore" to "play store",
        "set things" to "settings",
        "setting" to "settings",
        "calender" to "calendar",
        "camra" to "camera",
        "crome" to "chrome",
        "google chrome" to "chrome"
    )

    @Suppress("DEPRECATION")
    fun refresh() {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }

        val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            pm.queryIntentActivities(mainIntent, 0)
        }

        synchronized(appMap) {
            appMap.clear()
            for (info in activities) {
                val label = info.loadLabel(pm).toString().trim().lowercase()
                val pkg = info.activityInfo.packageName
                if (label.isNotEmpty() && pkg != context.packageName) {
                    appMap[label] = pkg
                }
            }
        }
    }

    fun findPackage(spokenName: String): Pair<String, String>? {
        val raw = spokenName.trim().lowercase().replace(Regex("[^a-z0-9\\s']"), "")
        if (raw.isEmpty()) return null
        val query = spokenAliases[raw] ?: raw
        val compactQuery = query.replace(" ", "")

        synchronized(appMap) {
            if (appMap.isEmpty()) refresh()

            appMap[query]?.let { return query to it }
            appMap.entries.firstOrNull { it.key.replace(" ", "") == compactQuery }
                ?.let { return it.key to it.value }
            appMap.entries.firstOrNull { it.key.startsWith(query) }
                ?.let { return it.key to it.value }
            appMap.entries.firstOrNull { it.key.contains(query) || query.contains(it.key) }
                ?.let { return it.key to it.value }

            // Fuzzy similarity fallback for slight accent/STT spelling drift
            if (compactQuery.length >= 3) {
                var bestMatch: Map.Entry<String, String>? = null
                var bestScore = 0.0
                for (entry in appMap.entries) {
                    val labelCompact = entry.key.replace(" ", "")
                    val score = similarity(compactQuery, labelCompact)
                    if (score > bestScore) {
                        bestScore = score
                        bestMatch = entry
                    }
                }
                if (bestMatch != null && bestScore >= 0.62) {
                    return bestMatch.key to bestMatch.value
                }
            }
            return null
        }
    }

    fun launchApp(packageName: String): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return true
    }

    private fun similarity(a: String, b: String): Double {
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 1.0
        val dist = levenshtein(a, b)
        return 1.0 - (dist.toDouble() / maxLen.toDouble())
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = temp
            }
        }
        return dp[b.length]
    }
}
