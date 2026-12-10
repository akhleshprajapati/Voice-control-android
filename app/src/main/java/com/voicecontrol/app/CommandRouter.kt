package com.voicecontrol.app

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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

    private val chainVerbs = Regex(
        "^(?:open|launch|start|play|search|message|send|type|write|tap|click|press|scroll|swipe|call|dial|whatsapp|sms|text|email)\\b",
        RegexOption.IGNORE_CASE
    )

    suspend fun run(context: Context, raw: String, confirmed: Boolean = false): ExecResult {
        val clean = stripPrefixes(raw)
        if (clean.isEmpty()) return ExecResult.Failed("Empty command.")
        if (SafetyFirewall.isDeviceLocked(context)) {
            return ExecResult.Blocked("Phone is locked. Unlock it manually first.")
        }

        val parts = clean.split(Regex("\\s+(?:and then|and)\\s+", RegexOption.IGNORE_CASE), limit = 2)
        if (parts.size == 2 && chainVerbs.containsMatchIn(parts[1].trim())) {
            val first = executeSingle(context, parts[0].trim(), confirmed)
            if (first !is ExecResult.Success) return first
            delay(1150L)
            val second = executeSingle(context, parts[1].trim(), confirmed)
            return if (second is ExecResult.Success) {
                ExecResult.Success("${first.message} →${second.message}")
            } else second
        }
        return executeSingle(context, clean, confirmed)
    }

    private suspend fun executeSingle(context: Context, cmd: String, confirmed: Boolean): ExecResult {
        val lower = cmd.lowercase()
        val a11y = VoiceAccessibility.instance

        // 1. Phone Calls (by number or fuzzy contact name)
        afterKeyword(cmd, listOf("call ", "dial ", "phone "))?.let { target ->
            return handleCall(context, target, confirmed)
        }

        // 2. Direct WhatsApp Message ("whatsapp Akhilesh Prajapati saying hii")
        afterKeyword(cmd, listOf("whatsapp ", "whats app "))?.let { rest ->
            return handleDirectWhatsApp(context, rest, confirmed)
        }

        // 3. Direct SMS ("text Mom I reached" / "sms 9876543210 hello")
        afterKeyword(cmd, listOf("send sms to ", "sms to ", "sms ", "text "))?.let { rest ->
            return handleSms(context, rest, confirmed)
        }

        // 4. Email ("email Pranav subject Meeting body Let's meet")
        afterKeyword(cmd, listOf("send email to ", "email to ", "send mail to ", "mail to ", "email ", "mail "))?.let { rest ->
            return handleEmail(context, rest, confirmed)
        }

        // 5. Open specific chat inside open messaging app
        val chatMatch = Regex("^(?:open|go to|show)\\s+(.+?)\\s+(?:chat|conversation)$", RegexOption.IGNORE_CASE).find(cmd)
        if (chatMatch != null) {
            return a11y?.openChatOrItem(chatMatch.groupValues[1]) ?: noA11y()
        }

        // 6. Send message inside currently open chat ("message hii" / "send message hii")
        afterKeyword(cmd, listOf("send message ", "message "))?.let { msg ->
            return a11y?.sendMessage(msg, confirmed) ?: noA11y()
        }

        return executeMediaAndSystem(context, cmd, lower, a11y, confirmed)
    }

    private fun handleCall(context: Context, rawTarget: String, confirmed: Boolean): ExecResult {
        val cleaned = rawTarget.replace(Regex("^(?:to|on)\\s+", RegexOption.IGNORE_CASE), "").trim()
        val digitsOnly = cleaned.replace(Regex("[^0-9+]"), "")
        val (displayName, number) = if (digitsOnly.count { it.isDigit() } >= 3) {
            digitsOnly to digitsOnly
        } else {
            val match = ContactHelper.findPhoneContact(context, cleaned)
                ?: return ExecResult.Failed(
                    if (!ContactHelper.hasContactsPermission(context)) "Grant Contacts permission first."
                    else "Contact '$cleaned' not found."
                )
            match.name to (match.phone ?: return ExecResult.Failed("No number for ${match.name}."))
        }

        when (val dec = SafetyFirewall.evaluate(context, null, "call $displayName")) {
            is Decision.Block -> return ExecResult.Blocked(dec.reason)
            is Decision.Confirm -> if (!confirmed) return ExecResult.Confirm(dec.reason, "call $cleaned")
            Decision.Allow -> Unit
        }

        val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED
        val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:${Uri.encode(number)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return ExecResult.Success("Calling $displayName")
    }

    private suspend fun handleDirectWhatsApp(context: Context, rest: String, confirmed: Boolean): ExecResult {
        val split = rest.split(Regex("\\s+(?:saying|message|msg|that)\\s+|,\\s*", RegexOption.IGNORE_CASE), limit = 2)
        val target = split[0].trim()
        val body = split.getOrNull(1)?.trim().orEmpty()

        val match = ContactHelper.findPhoneContact(context, target)
            ?: return ExecResult.Failed("Contact '$target' not found.")
        val rawDigits = (match.phone ?: "").replace(Regex("[^0-9]"), "")
        if (rawDigits.length < 7) return ExecResult.Failed("Invalid number for ${match.name}.")
        val intlDigits = if (rawDigits.length == 10) "91$rawDigits" else rawDigits

        if (body.isNotEmpty()) {
            when (val dec = SafetyFirewall.evaluate(context, "com.whatsapp", "send WhatsApp to ${match.name}:$body")) {
                is Decision.Block -> return ExecResult.Blocked(dec.reason)
                is Decision.Confirm -> if (!confirmed) return ExecResult.Confirm(dec.reason, "whatsapp $rest")
                Decision.Allow -> Unit
            }
        }

        val encoded = URLEncoder.encode(body, "UTF-8")
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$intlDigits&text=$encoded")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        if (body.isNotEmpty()) {
            delay(1350L)
            VoiceAccessibility.instance?.clickText("send", confirmed = true, skipEditable = true)
            return ExecResult.Success("WhatsApp to ${match.name}")
        }
        return ExecResult.Success("Opened WhatsApp chat with ${match.name}")
    }

    private fun handleSms(context: Context, rest: String, confirmed: Boolean): ExecResult {
        val split = rest.split(Regex("\\s+(?:saying|message|that)\\s+", RegexOption.IGNORE_CASE), limit = 2)
        val target = split[0].trim()
        val body = split.getOrNull(1)?.trim().orEmpty()

        val digits = target.replace(Regex("[^0-9+]"), "")
        val (name, number) = if (digits.count { it.isDigit() } >= 3) {
            digits to digits
        } else {
            val match = ContactHelper.findPhoneContact(context, target)
                ?: return ExecResult.Failed("Contact '$target' not found.")
            match.name to (match.phone ?: return ExecResult.Failed("No number for ${match.name}."))
        }

        when (val dec = SafetyFirewall.evaluate(context, null, "send SMS to $name:$body")) {
            is Decision.Block -> return ExecResult.Blocked(dec.reason)
            is Decision.Confirm -> if (!confirmed) return ExecResult.Confirm(dec.reason, "sms $rest")
            Decision.Allow -> Unit
        }

        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}")).apply {
            putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return ExecResult.Success("Prepared SMS to $name")
    }

    private suspend fun handleEmail(context: Context, rest: String, confirmed: Boolean): ExecResult {
        val subjSplit = rest.split(Regex("\\s+subject\\s+", RegexOption.IGNORE_CASE), limit = 2)
        val recipientPart = subjSplit[0].trim()
        var subject = ""
        var body = ""

        if (subjSplit.size == 2) {
            val bodySplit = subjSplit[1].split(Regex("\\s+(?:body|saying|message)\\s+", RegexOption.IGNORE_CASE), limit = 2)
            subject = bodySplit[0].trim()
            body = bodySplit.getOrNull(1)?.trim().orEmpty()
        } else {
            val saySplit = rest.split(Regex("\\s+(?:saying|message|about)\\s+", RegexOption.IGNORE_CASE), limit = 2)
            if (saySplit.size == 2) body = saySplit[1].trim()
        }

        val cleanTarget = recipientPart.split(Regex("\\s+(?:saying|message|about)\\s+", RegexOption.IGNORE_CASE))[0].trim()
        val (name, email) = if (cleanTarget.contains("@")) {
            cleanTarget to cleanTarget
        } else {
            val match = ContactHelper.findEmailContact(context, cleanTarget)
                ?: return ExecResult.Failed("Email contact '$cleanTarget' not found.")
            match.name to (match.email ?: return ExecResult.Failed("No email saved for ${match.name}."))
        }

        when (val dec = SafetyFirewall.evaluate(context, null, "send email to $name")) {
            is Decision.Block -> return ExecResult.Blocked(dec.reason)
            is Decision.Confirm -> if (!confirmed) return ExecResult.Confirm(dec.reason, "email $rest")
            Decision.Allow -> Unit
        }

        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(email)}")).apply {
            if (subject.isNotEmpty()) putExtra(Intent.EXTRA_SUBJECT, subject)
            if (body.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        delay(1100L)
        VoiceAccessibility.instance?.clickText("send", confirmed = true, skipEditable = true)
        return ExecResult.Success("Email ready for $name")
    }

    private suspend fun executeMediaAndSystem(
        context: Context,
        cmd: String,
        lower: String,
        a11y: VoiceAccessibility?,
        confirmed: Boolean
    ): ExecResult {
        // 7. Media & YouTube Playback ("play song alfaaz", "play 1st song", "pause", "next song")
        if (lower == "play" || lower == "pause" || lower == "resume" || lower == "stop music") {
            return dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "Toggled playback")
        }
        if (lower == "next" || lower == "next song" || lower == "next video" || lower == "skip") {
            return dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT, "Next track")
        }
        if (lower == "previous" || lower == "previous song" || lower == "previous video") {
            return dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Previous track")
        }

        afterKeyword(cmd, listOf("play "))?.let { rawPlay ->
            val ordIdx = parseOrdinalIndex(rawPlay)
            if (ordIdx != null) {
                return a11y?.playResult(ordIdx) ?: noA11y()
            }
            val wantsYouTube = rawPlay.lowercase().contains("youtube")
            val songQuery = rawPlay
                .replace(Regex("^(?:song|video|music|track)\\s+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+(?:on|in)\\s+youtube$", RegexOption.IGNORE_CASE), "")
                .trim()
            if (songQuery.isEmpty()) return a11y?.playResult(0) ?: noA11y()

            val currentPkg = a11y?.rootInActiveWindow?.packageName?.toString().orEmpty()
            if (wantsYouTube || currentPkg.isEmpty() || currentPkg == context.packageName) {
                val yt = findApp(context, "youtube")
                if (yt != null) {
                    context.packageManager.getLaunchIntentForPackage(yt.second)?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }?.let { context.startActivity(it); delay(1350L) }
                }
            }
            return a11y?.searchAndPlay(songQuery) ?: noA11y()
        }

        // 8. Alarms & Timers
        if (lower.startsWith("set alarm") || lower.startsWith("alarm for") || lower.startsWith("wake me up")) {
            return handleAlarm(context, lower)
        }
        if (lower.startsWith("set timer") || lower.startsWith("timer for") || lower.startsWith("start timer")) {
            return handleTimer(context, lower)
        }

        // 9. Flashlight / Torch
        if (lower.contains("flashlight") || lower.contains("torch")) {
            val turnOn = !lower.contains("off")
            return toggleTorch(context, turnOn)
        }

        // 10. Quick Settings, Camera, Maps & Info
        when {
            lower.contains("wi-fi") || lower.contains("wifi") -> {
                val act = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS
                context.startActivity(Intent(act).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return ExecResult.Success("Opened Wi-Fi")
            }
            lower.contains("bluetooth") -> {
                context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return ExecResult.Success("Opened Bluetooth")
            }
            lower.contains("take a photo") || lower.contains("take photo") || lower.contains("take a selfie") -> {
                context.startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return ExecResult.Success("Opened Camera")
            }
            lower == "what time is it" || lower == "current time" || lower == "time" -> {
                val now = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
                return ExecResult.Success("It is $now")
            }
            lower.contains("battery") -> {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                return ExecResult.Success("Battery is $pct%")
            }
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
            lower == "mute" || lower == "mute volume" ->
                return adjustVolume(context, AudioManager.ADJUST_MUTE, "Muted")
        }

        afterKeyword(cmd, listOf("navigate to ", "directions to "))?.let { place ->
            val uri = Uri.parse("google.navigation:q=${Uri.encode(place)}")
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return ExecResult.Success("Navigating to $place")
        }

        // 11. Open Installed App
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

        // 12. Screen Search, Typing & Direct Tap
        afterKeyword(cmd, listOf("search google for ", "google "))?.let { q ->
            val uri = Uri.parse("https://www.google.com/search?q=${Uri.encode(q)}")
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return ExecResult.Success("Searched Google for $q")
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

    private fun parseOrdinalIndex(text: String): Int? {
        val low = text.lowercase()
        if (!low.contains("song") && !low.contains("video") && !low.contains("result") && !low.contains("track")) {
            return null
        }
        return when {
            low.contains("1st") || low.contains("first") || low.contains("one") -> 0
            low.contains("2nd") || low.contains("second") -> 1
            low.contains("3rd") || low.contains("third") -> 2
            low.contains("4th") || low.contains("fourth") -> 3
            low.contains("5th") || low.contains("fifth") -> 4
            else -> null
        }
    }

    private fun handleAlarm(context: Context, lower: String): ExecResult {
        val m = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?)?").find(lower)
            ?: return ExecResult.Failed("Say a time like 'set alarm for 6:30 AM'.")
        var hour = m.groupValues[1].toIntOrNull() ?: return ExecResult.Failed("Invalid hour.")
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val ampm = m.groupValues[3].replace(".", "")
        if (ampm == "pm" && hour < 12) hour += 12
        if (ampm == "am" && hour == 12) hour = 0
        if (hour !in 0..23 || min !in 0..59) return ExecResult.Failed("Invalid alarm time.")

        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, min)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return ExecResult.Success("Alarm set for %02d:%02d".format(hour, min))
    }

    private fun handleTimer(context: Context, lower: String): ExecResult {
        val m = Regex("(\\d+)\\s*(second|seconds|sec|minute|minutes|min|hour|hours)").find(lower)
            ?: return ExecResult.Failed("Say a duration like 'set timer for 5 minutes'.")
        val num = m.groupValues[1].toIntOrNull() ?: return ExecResult.Failed("Invalid duration.")
        val unit = m.groupValues[2]
        val secs = when {
            unit.startsWith("hour") -> num * 3600
            unit.startsWith("min") -> num * 60
            else -> num
        }
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, secs)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return ExecResult.Success("Timer set for $num $unit")
    }

    private fun toggleTorch(context: Context, enable: Boolean): ExecResult {
        return runCatching {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull { cid ->
                val chars = cm.getCameraCharacteristics(cid)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.first()
            cm.setTorchMode(id, enable)
            ExecResult.Success(if (enable) "Flashlight on" else "Flashlight off")
        }.getOrElse { ExecResult.Failed("Flashlight unavailable.") }
    }

    private fun dispatchMediaKey(context: Context, keyCode: Int, label: String): ExecResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return ExecResult.Success(label)
    }

    private fun noA11y() = ExecResult.Failed("Enable Accessibility Service first.")

    private fun adjustVolume(context: Context, dir: Int, label: String): ExecResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
        return ExecResult.Success(label)
    }

    private fun stripPrefixes(raw: String): String {
        var text = raw.trim()
            .replace(Regex("\\s+"), " ")
            .replace(Regex("\\b(\\w+)(\\s+\\1\\b)+", RegexOption.IGNORE_CASE), "$1")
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
            if (low.startsWith(kw)) {
                val rest = text.substring(kw.length).trim()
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
            return if (best != null && bestScore >= 0.72) best.key to best.value else null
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
