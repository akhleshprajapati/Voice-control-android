package com.voicecontrol.app

import android.app.KeyguardManager
import android.content.Context

sealed interface Decision {
    data object Allow : Decision
    data class Confirm(val reason: String) : Decision
    data class Block(val reason: String) : Decision
}

object SafetyFirewall {
    private val blockedPackages = setOf(
        "com.google.android.apps.nbu.paisa.user",
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.csam.icici.bank.imobile",
        "com.sbi.lotusintouch",
        "com.axis.mobile",
        "com.snapwork.hdfc",
        "com.kotak.mobile.banking",
        "com.dreamplug.androidapp",
        "com.android.vending"
    )

    private val blockedPkgTokens = listOf(
        "upi", "bank", "pay", "wallet", "bhim", "cred", "razorpay", "stripe", "keyguard"
    )

    private val hardBlockKeywords = listOf(
        "factory reset", "erase all", "wipe data", "format phone",
        "uninstall", "deactivate admin", "disable accessibility",
        "pay now", "send money", "upi pin", "password", "passcode"
    )

    private val confirmKeywords = listOf(
        "send", "call ", "dial ", "delete", "remove", "transfer", "submit"
    )

    fun isDeviceLocked(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return true
        return km.isKeyguardLocked || km.isDeviceLocked
    }

    fun isProtectedPackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        val lower = pkg.lowercase()
        if (lower in blockedPackages) return true
        return blockedPkgTokens.any { lower.contains(it) }
    }

    fun evaluate(
        context: Context,
        targetPkg: String?,
        actionText: String,
        isPassword: Boolean = false
    ): Decision {
        if (isDeviceLocked(context)) {
            return Decision.Block("Phone is locked. Unlock it manually first.")
        }
        if (isPassword) {
            return Decision.Block("Password and PIN fields are protected.")
        }
        if (isProtectedPackage(targetPkg)) {
            return Decision.Block("Banking, UPI, and payment apps are permanently blocked.")
        }

        val lower = actionText.lowercase()
        if (hardBlockKeywords.any { lower.contains(it) }) {
            return Decision.Block("Blocked sensitive or destructive command.")
        }
        if (confirmKeywords.any { lower.contains(it) }) {
            return Decision.Confirm("Confirm: $actionText?")
        }
        return Decision.Allow
    }
}
