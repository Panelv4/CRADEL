package dev.phoneagent.policy

import org.junit.Assert.assertEquals
import org.junit.Test

class AppClassificationTest {

    private fun cat(pkg: String, activity: String? = null, label: String? = null) =
        AppClassification.classify(pkg, activity, label)

    @Test
    fun `banking apps are caught by package token`() {
        listOf(
            "com.icici.bank", "com.sbi.SBIFreedomPlus", "com.google.android.apps.nbu.paisa.user",
            "com.phonepe.app", "net.one97.paytm", "com.paypal.android.p2pmobile",
            "com.ubercab.eats" // contains no token, must be NORMAL
        ).forEachIndexed { index, pkg ->
            val expected = if (index == 6) AppClassification.Category.NORMAL
            else AppClassification.Category.FINANCIAL_OR_SECRETS
            assertEquals(pkg, expected, cat(pkg))
        }
    }

    @Test
    fun `password managers and authenticators are caught`() {
        listOf(
            "com.x8bit.bitwarden", "com.onepassword.android", "com.authy.authy",
            "com.google.android.apps.authenticator2", "org.keepassdroid"
        ).forEach {
            assertEquals(it, AppClassification.Category.FINANCIAL_OR_SECRETS, cat(it))
        }
    }

    @Test
    fun `security settings pages are caught by activity name`() {
        assertEquals(
            AppClassification.Category.SECURITY_SETTINGS,
            cat("com.android.settings", "com.android.settings.password.ConfirmLockPassword")
        )
        assertEquals(
            AppClassification.Category.SECURITY_SETTINGS,
            cat("com.android.settings", "com.android.settings.Settings\$SecurityDashboardActivity")
        )
    }

    @Test
    fun `a brand-only package id is NOT detected - documented limitation`() {
        // Nothing here contains a bank keyword, so category-based blocking cannot catch it.
        // This is why FLAG_SECURE and the manual denylist exist as the real defences.
        assertEquals(AppClassification.Category.NORMAL, cat("com.example.zzbrand"))
    }

    @Test
    fun `ordinary apps are normal`() {
        listOf("com.whatsapp", "com.android.chrome", "org.telegram.messenger", "com.spotify.music")
            .forEach { assertEquals(it, AppClassification.Category.NORMAL, cat(it)) }
    }

    @Test
    fun `the settings app itself is normal`() {
        assertEquals(
            AppClassification.Category.NORMAL,
            cat("com.android.settings", "com.android.settings.Settings")
        )
    }

    @Test
    fun `null and empty packages do not crash`() {
        assertEquals(AppClassification.Category.NORMAL, cat("", null, null))
    }

    @Test
    fun `app labels are considered too`() {
        assertEquals(
            AppClassification.Category.FINANCIAL_OR_SECRETS,
            cat("com.example.a1", null, "My Bank")
        )
    }
}
