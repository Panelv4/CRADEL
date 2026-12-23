package dev.phoneagent.ui.setup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils

/**
 * Live permission checks. These mirror what actually gates the agent at runtime, so the
 * onboarding screen cannot claim "ready" when the loop would fail.
 *
 * P3: these are ANDROID-owned permissions, completely separate from PhoneAgent action
 * approvals (RiskClass / ApprovalBroker). The app can never grant itself an Android
 * permission — it can only ask, and only when a feature actually needs one.
 */
data class PermissionState(
    val accessibility: Boolean,
    val notifications: Boolean,
    val overlay: Boolean,
    val batteryExempt: Boolean,
    /** T-1: READ_CONTACTS — checked, never requested here (ProfileSetup owns asks). */
    val contacts: Boolean = false,
    /** T-1: SEND_SMS — checked; without it send_sms hands off to the SMS app. */
    val sms: Boolean = false,
) {
    /** Accessibility is the only hard requirement to observe and act. */
    val coreReady: Boolean get() = accessibility
}

/**
 * P3: the five states a permission can be in. Android is the only authority that
 * reports GRANTED; nothing here may fabricate a grant.
 */
enum class PermissionStatus {
    /** Never asked (runtime permissions only). */
    NOT_REQUESTED,
    /** Android reported granted. */
    GRANTED,
    /** Denied once; can be asked again. */
    DENIED,
    /** Denied with "don't ask again" — the user must change it in system settings. */
    PERMANENTLY_DENIED,
    /** Not a runtime dialog at all (accessibility, overlay, battery exemption): the
     * user flips it in system settings; the app only opens the right settings page. */
    REQUIRES_SYSTEM_SETTINGS,
}

/**
 * Pure classification of permission state — unit tested so the UI can never claim a
 * state Android did not report (P3.8).
 */
object PermissionStatusPolicy {

    fun ofRuntime(granted: Boolean, everRequested: Boolean, canShowRationale: Boolean): PermissionStatus =
        when {
            granted -> PermissionStatus.GRANTED
            !everRequested -> PermissionStatus.NOT_REQUESTED
            canShowRationale -> PermissionStatus.DENIED
            else -> PermissionStatus.PERMANENTLY_DENIED
        }

    fun ofSystemSetting(granted: Boolean): PermissionStatus =
        if (granted) PermissionStatus.GRANTED else PermissionStatus.REQUIRES_SYSTEM_SETTINGS

    /** Never re-request a permission that is already granted (P3.5). */
    fun shouldRequestRuntime(granted: Boolean): Boolean = !granted

    /** Shown before any system dialog so the ask is explained (P3.6). */
    val NOTIFICATION_RATIONALE: String =
        "Notifications show task progress and the approval prompt while you're in another " +
            "app. PhoneAgent asks only for this — never unrelated permissions — and Android " +
            "always has the final say."
}

enum class Oem {
    REALME, XIAOMI, SAMSUNG, HUAWEI, ONEPLUS, OTHER;

    companion object {
        fun detect(): Oem {
            val m = Build.MANUFACTURER.lowercase()
            val b = Build.BRAND.lowercase()
            return when {
                m.contains("realme") -> REALME
                m.contains("xiaomi") || m.contains("redmi") || b.contains("poco") -> XIAOMI
                m.contains("samsung") -> SAMSUNG
                m.contains("huawei") || m.contains("honor") -> HUAWEI
                m.contains("oneplus") || m.contains("oppo") || m.contains("vivo") -> ONEPLUS
                else -> OTHER
            }
        }
    }
}

object PermissionChecks {

    /** Android 13+ requires this before the accessibility toggle can be enabled for a sideloaded app. */
    val restrictedSettingsMatters: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun accessibilityEnabled(context: Context): Boolean {
        val expected = "${context.packageName}/${dev.phoneagent.service.PhoneAgentAccessibilityService::class.java.name}"
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        if (TextUtils.isEmpty(enabled)) return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    fun notificationsGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun overlayGranted(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun batteryExempt(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun readAll(context: Context): PermissionState = PermissionState(
        accessibility = accessibilityEnabled(context),
        notifications = notificationsGranted(context),
        overlay = overlayGranted(context),
        batteryExempt = batteryExempt(context),
        contacts = contactsGranted(context),
        sms = smsGranted(context)
    )

    /** T-1: READ_CONTACTS — checked only; ProfileSetup owns the request flow. */
    fun contactsGranted(context: Context): Boolean =
        context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /** T-1: SEND_SMS — checked only; send_sms degrades to an SMS-app handoff without it. */
    fun smsGranted(context: Context): Boolean =
        context.checkSelfPermission(android.Manifest.permission.SEND_SMS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    // --- P3: honest per-permission state ------------------------------------------------------

    private const val PREFS = "phoneagent_permissions"
    private const val KEY_NOTIFICATIONS_ASKED = "notifications_asked"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Records that the system dialog was actually shown (so DENIED vs NOT_REQUESTED is knowable). */
    fun markNotificationsRequested(context: Context) {
        prefs(context).edit().putBoolean(KEY_NOTIFICATIONS_ASKED, true).apply()
    }

    fun wasNotificationsRequested(context: Context): Boolean =
        prefs(context).getBoolean(KEY_NOTIFICATIONS_ASKED, false)

    /**
     * Notification permission state. [canShowRationale] comes from the Activity
     * (Activity.shouldShowRequestPermissionRationale); false before the first ask
     * is distinguished from a permanent denial by the requested flag.
     */
    fun notificationStatus(context: Context, canShowRationale: Boolean = false): PermissionStatus =
        PermissionStatusPolicy.ofRuntime(
            granted = notificationsGranted(context),
            everRequested = wasNotificationsRequested(context),
            canShowRationale = canShowRationale,
        )

    /** System-settings permissions: off is always REQUIRES_SYSTEM_SETTINGS, never "denied dialog". */
    fun accessibilityStatus(context: Context): PermissionStatus =
        PermissionStatusPolicy.ofSystemSetting(accessibilityEnabled(context))

    fun overlayStatus(context: Context): PermissionStatus =
        PermissionStatusPolicy.ofSystemSetting(overlayGranted(context))

    fun batteryStatus(context: Context): PermissionStatus =
        PermissionStatusPolicy.ofSystemSetting(batteryExempt(context))

    // --- Intents the user taps to fix things ------------------------------------------------

    fun accessibilitySettingsIntent(): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun overlaySettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            .setData(Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    @Suppress("BatteryLife")
    fun batterySettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Opens the OEM autostart screen when it exists; null means we fall back to app details. */
    fun oemAutostartIntent(): Intent? {
        val candidates = when (Oem.detect()) {
            Oem.REALME, Oem.ONEPLUS -> listOf(
                "com.oplus.safecenter/.powermanager.PowerMainActivity",
                "com.coloros.safecenter/.startupapp.StartupAppListActivity",
                "com.oppo.safe/.permission.startup.StartupAppListActivity"
            )
            Oem.XIAOMI -> listOf("com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity")
            Oem.HUAWEI -> listOf("com.huawei.systemmanager/.startupmgr.ui.StartupNormalAppListActivity")
            Oem.SAMSUNG -> listOf("com.samsung.android.lool/com.samsung.android.sm.ui.battery.BatteryActivity")
            Oem.OTHER -> emptyList()
        }
        for (component in candidates) {
            val intent = Intent().setClassName(
                component.substringBefore('/'),
                component.substringAfter('/')
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(PhoneAgentAppContextHolder.context.packageManager) != null) {
                return intent
            }
        }
        return null
    }
}

/** Cheap way to give [PermissionChecks.oemAutostartIntent] a package manager without plumbing. */
internal object PhoneAgentAppContextHolder {
    val context: Context get() = dev.phoneagent.PhoneAgentApp.instance
}
