package dev.phoneagent.policy

/**
 * Decides how much trust a foreground app gets.
 *
 * Default-deny by category, not by a list of company names: a new banking app you install
 * tomorrow must be denied without an app update. Matching runs on the package id AND the
 * activity name AND (when available) the app label, all lowercased.
 *
 * Pure Kotlin, unit tested against real-world package names.
 */
object AppClassification {

    enum class Category {
        /** Never read, never act. Banking, wallets, authenticators, password managers. */
        FINANCIAL_OR_SECRETS,
        /** Device/account security: lock screen, biometrics, device admin, Play Protect. */
        SECURITY_SETTINGS,
        /** Everything else. */
        NORMAL
    }

    /**
     * Package-id and activity fragments that mean "money or secrets".
     * Kept deliberately broad: a false positive costs one manual confirmation, a false negative
     * costs a leaked bank screen.
     */
    private val MONEY_OR_SECRET_TOKENS = listOf(
        "bank", "banking", ".pay", "payment", "wallet", "upi", "venmo", "paypal", "cashapp",
        "stripe", "razorpay", "phonepe", "gpay", "google.android.apps.nbu.paisa",
        "password", "passwords", "keepass", "bitwarden", "1password", "lastpass", "dashlane",
        "enpass", "authenticator", "authy", "totp", "otp", "2fa", "credential",
        "broker", "trading", "invest", "mutual", "zerodha", "groww", "binance", "coinbase",
        "crypto", "metamask", "trustwallet",
        // Real package fragments for large banks. A brand-only id (e.g. "com.sbi.app") cannot be
        // detected by keywords at all, which is why banking apps also carry FLAG_SECURE and why
        // the denylist exists. This list is a convenience, not a guarantee.
        ".sbi", "icici", "hdfc", "axis", "kotak", "yesbank", "idfc", "pnb", "canara",
        "federalbank", "indusind", "paytm", "mobikwik", "freecharge", "bhim"
    )

    /** Activity/package fragments that mean device security (settings sub-pages included). */
    private val SECURITY_TOKENS = listOf(
        "securitysettings", "deviceadmin", "deviceadminadd", "biometric", "fingerprint",
        "lockscreen", "screenlock", "passwordsettings", "trustagent", "credentialconfirm",
        "confirmdevicecredential", "confirmlockpattern", "confirmlockpassword",
        "permissioncontroller", "apppermission", "packagemanager", "installapp",
        "uninstallapp", "devicepolicy", "vendor.security", "com.android.settings.security",
        "securitydashboard", "settings.security", "securitysettingsdashboard",
        "privacy", "specialaccess", "notificationaccess", "accessibilitysettings"
    )

    /**
     * Apps that are part of the OS surface and must stay usable, even though their package id
     * contains "settings". Without this the setup flow itself would be blocked.
     */
    private val ALWAYS_ALLOWED = setOf(
        "com.android.settings",
        "com.android.systemui",
        "com.google.android.settings",
        "dev.phoneagent"
    )

    fun classify(packageName: String?, activityName: String? = null, label: String? = null): Category {
        val pkg = (packageName ?: "").lowercase()
        val act = (activityName ?: "").lowercase()
        val lbl = (label ?: "").lowercase()
        val haystack = "$pkg $act $lbl"

        // Security sub-pages of the Settings app must still be treated as security.
        if (act.isNotEmpty() && SECURITY_TOKENS.any { act.contains(it) }) {
            return Category.SECURITY_SETTINGS
        }
        if (MONEY_OR_SECRET_TOKENS.any { haystack.contains(it) }) {
            // com.android.settings itself is never financial even if a page mentions "password".
            if (pkg in ALWAYS_ALLOWED && act.isEmpty()) return Category.NORMAL
            return Category.FINANCIAL_OR_SECRETS
        }
        if (SECURITY_TOKENS.any { pkg.contains(it) }) {
            return Category.SECURITY_SETTINGS
        }
        return Category.NORMAL
    }

    /** Human explanation for the audit log and the run view. */
    fun describe(category: Category): String = when (category) {
        Category.FINANCIAL_OR_SECRETS ->
            "this looks like a banking, wallet, password-manager or authenticator app"
        Category.SECURITY_SETTINGS ->
            "this is a device/account security screen (lock screen, biometrics, permissions, installs)"
        Category.NORMAL -> "ordinary app"
    }
}
