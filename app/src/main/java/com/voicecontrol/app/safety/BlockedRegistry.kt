package com.voicecontrol.app.safety

object BlockedRegistry {

    // Payment, UPI, banking, Play billing, and Android security apps (hard blocked)
    val blockedPackages: Set<String> = setOf(
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app",                        // PhonePe
        "net.one97.paytm",                        // Paytm
        "in.org.npci.upiapp",                     // BHIM UPI
        "com.dreamplug.androidapp",               // CRED
        "com.mobikwik_new",                       // MobiKwik
        "com.freecharge.android",                 // Freecharge
        "com.sbi.lotusintouch",                   // YONO SBI
        "com.snapwork.hdfc",                      // HDFC Bank
        "com.csam.icici.bank.imobile",            // iMobile Pay
        "com.axis.mobile",                        // Axis Mobile
        "com.msf.kbank.mobile",                   // Kotak Bank
        "com.android.vending",                    // Play Store purchases
        "com.android.permissioncontroller",       // Android permission grant dialogs
        "com.google.android.permissioncontroller" // Google permission controller
    )

    // Extra safety catch for any other banking or UPI app installed on the phone
    private val blockedPackageKeywords: List<String> = listOf(
        ".bank", "banking", "netbanking", "upi", "paisa", "wallet"
    )

    // Screen buttons or voice targets that are ALWAYS blocked
    val blockedActionKeywords: List<String> = listOf(
        "upi pin", "enter pin", "cvv", "card number",
        "pay now", "proceed to pay", "send money", "transfer money",
        "confirm payment", "place order", "place your order", "buy now", "checkout",
        "factory reset", "erase all data", "reset phone",
        "uninstall", "clear storage", "clear data", "force stop",
        "device admin", "format sd", "disable accessibility"
    )

    // Actions that are allowed ONLY after the user verbally confirms
    val confirmationKeywords: List<String> = listOf(
        "send", "post", "publish", "delete", "remove", "call", "dial"
    )

    fun isBlockedPackage(packageName: String): Boolean {
        val normalized = packageName.lowercase()
        if (normalized in blockedPackages) return true
        return blockedPackageKeywords.any { it in normalized }
    }
}
