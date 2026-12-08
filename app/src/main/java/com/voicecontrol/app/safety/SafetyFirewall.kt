package com.voicecontrol.app.safety

import android.app.KeyguardManager
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

sealed interface SafetyDecision {
    data object Allow : SafetyDecision
    data class RequireConfirmation(val reason: String) : SafetyDecision
    data class Block(val reason: String) : SafetyDecision
}

@Singleton
class SafetyFirewall @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val keyguardManager: KeyguardManager =
        context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

    fun isDeviceLocked(): Boolean {
        return keyguardManager.isKeyguardLocked
    }

    /**
     * Checked BEFORE reading the screen so banking/payment data or lock screen info
     * is never inspected or stored in memory.
     */
    fun isScreenSafeToRead(packageName: String?): Boolean {
        if (isDeviceLocked()) return false
        if (packageName.isNullOrBlank()) return false
        return !BlockedRegistry.isBlockedPackage(packageName)
    }

    /**
     * Checked BEFORE executing any click, type, or app launch.
     */
    fun evaluateAction(
        packageName: String?,
        targetText: String,
        isPasswordField: Boolean
    ): SafetyDecision {
        if (isDeviceLocked()) {
            return SafetyDecision.Block("Phone is locked. Please unlock it manually.")
        }

        if (isPasswordField) {
            return SafetyDecision.Block("Password and PIN fields are blocked for security.")
        }

        if (!packageName.isNullOrBlank() && BlockedRegistry.isBlockedPackage(packageName)) {
            return SafetyDecision.Block("Payment, banking, and system security apps are blocked.")
        }

        val normalized = targetText.lowercase()

        val blockedMatch = BlockedRegistry.blockedActionKeywords.firstOrNull { it in normalized }
        if (blockedMatch != null) {
            return SafetyDecision.Block("Blocked payment or device-harm action: '$blockedMatch'.")
        }

        val confirmMatch = BlockedRegistry.confirmationKeywords.firstOrNull { it in normalized }
        if (confirmMatch != null) {
            return SafetyDecision.RequireConfirmation("Please confirm before performing: '$targetText'.")
        }

        return SafetyDecision.Allow
    }
}
