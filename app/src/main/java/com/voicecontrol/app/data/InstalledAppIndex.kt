package com.voicecontrol.app.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class InstalledAppIndex @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val appMap = LinkedHashMap<String, String>()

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

    fun findPackage(spokenName: String): String? {
        val query = spokenName.trim().lowercase()
        if (query.isEmpty()) return null

        synchronized(appMap) {
            if (appMap.isEmpty()) refresh()
            return appMap[query]
                ?: appMap.entries.firstOrNull { it.key.startsWith(query) }?.value
                ?: appMap.entries.firstOrNull { it.key.contains(query) }?.value
        }
    }

    fun launchApp(packageName: String): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return true
    }
}
