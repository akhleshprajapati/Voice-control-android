package com.voicecontrol.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import kotlin.math.max

data class ContactMatch(
    val name: String,
    val phone: String? = null,
    val email: String? = null,
    val score: Double = 0.0
)

object ContactHelper {

    fun hasContactsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    fun findPhoneContact(context: Context, spokenName: String): ContactMatch? {
        if (!hasContactsPermission(context)) return null
        val contacts = LinkedHashMap<String, String>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null, null, null
            )?.use { c ->
                val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (c.moveToNext()) {
                    val name = c.getString(nameIdx)?.trim().orEmpty()
                    val num = c.getString(numIdx)?.trim().orEmpty()
                    if (name.isNotEmpty() && num.isNotEmpty() && !contacts.containsKey(name)) {
                        contacts[name] = num
                    }
                }
            }
        }
        val best = pickBestName(spokenName, contacts.keys) ?: return null
        return ContactMatch(name = best.first, phone = contacts[best.first], score = best.second)
    }

    fun findEmailContact(context: Context, spokenName: String): ContactMatch? {
        if (!hasContactsPermission(context)) return null
        val contacts = LinkedHashMap<String, String>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Email.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Email.ADDRESS
                ),
                null, null, null
            )?.use { c ->
                val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Email.DISPLAY_NAME)
                val mailIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
                while (c.moveToNext()) {
                    val name = c.getString(nameIdx)?.trim().orEmpty()
                    val mail = c.getString(mailIdx)?.trim().orEmpty()
                    if (name.isNotEmpty() && mail.isNotEmpty() && !contacts.containsKey(name)) {
                        contacts[name] = mail
                    }
                }
            }
        }
        val best = pickBestName(spokenName, contacts.keys) ?: return null
        return ContactMatch(name = best.first, email = contacts[best.first], score = best.second)
    }

    fun pickBestName(spoken: String, candidates: Iterable<String>): Pair<String, Double>? {
        var bestName: String? = null
        var bestScore = 0.0
        for (cand in candidates) {
            val score = matchScore(spoken, cand)
            if (score > bestScore) {
                bestScore = score
                bestName = cand
            }
        }
        return if (bestName != null && bestScore >= 0.82) bestName to bestScore else null
    }

    fun matchScore(spokenRaw: String, candidateRaw: String): Double {
        val a = normalize(spokenRaw)
        val b = normalize(candidateRaw)
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0

        val aTokens = a.split(" ")
        val bTokens = b.split(" ")
        if (aTokens.size >= 2 && bTokens.size >= aTokens.size) {
            val allMatch = aTokens.indices.all { i -> tokenSimilarity(aTokens[i], bTokens[i]) >= 0.82 }
            if (allMatch) return 0.92
        }

        if (a.first() != b.first()) return 0.0
        val compactA = a.replace(" ", "")
        val compactB = b.replace(" ", "")
        val maxLen = max(compactA.length, compactB.length)
        if (maxLen < 4) return 0.0
        return 1.0 - (levenshtein(compactA, compactB).toDouble() / maxLen)
    }

    private fun tokenSimilarity(t1: String, t2: String): Double {
        if (t1 == t2) return 1.0
        if (t1.isEmpty() || t2.isEmpty() || t1.first() != t2.first()) return 0.0
        val maxLen = max(t1.length, t2.length)
        return 1.0 - (levenshtein(t1, t2).toDouble() / maxLen)
    }

    private fun normalize(s: String): String =
        s.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }
}
