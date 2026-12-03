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
 */
data class PermissionState(
    val accessibility: Boolean,
    val notifications: Boolean,
    val overlay: Boolean,
    val batteryExempt: Boolean
) {
    /** Accessibility is the only hard requirement to observe and act. */
    val coreReady: Boolean get() = accessibility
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
        batteryExempt = batteryExempt(context)
    )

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
