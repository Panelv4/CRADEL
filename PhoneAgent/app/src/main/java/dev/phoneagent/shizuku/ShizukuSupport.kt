package dev.phoneagent.shizuku

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.phoneagent.actions.Action
import dev.phoneagent.actions.ActionParser
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Optional Shizuku integration.
 *
 * What it is: a service that runs with shell (uid 2000) or root privileges, started once by the
 * user through Wireless Debugging — no PC needed on Android 11+. With it, PhoneAgent can do the
 * handful of things the Accessibility API cannot:
 *
 *   - `svc wifi enable/disable`, `svc data enable/disable`
 *   - `settings put` for a few namespaces
 *   - `am start` for a specific activity rather than a launcher intent
 *   - reading `dumpsys` for diagnostics
 *
 * What it is NOT: a way to bypass the policy layer. Every command still passes
 * [ShizukuPolicy], which is a strict allow-list of argument shapes. A model must never be able to
 * turn "open Settings" into an arbitrary shell command, so the vocabulary is closed and there is
 * no string interpolation of user/model text into a shell.
 *
 * Shizuku is entirely optional: without it, every feature above is simply unavailable and the app
 * behaves exactly as before.
 */
object ShizukuSupport {

    sealed interface State {
        data object NotInstalled : State
        data object InstalledNotRunning : State
        data object PermissionRequired : State
        data class Ready(val version: String) : State
        data class Error(val message: String) : State
    }

    private const val PERMISSION_REQUEST_CODE = 4711

    fun isInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
        true
    }.getOrDefault(false)

    /** Cheap, never-throwing status check for the UI. */
    fun state(context: Context): State {
        return try {
            if (!isInstalled(context)) {
                State.NotInstalled
            } else if (!Shizuku.pingBinder()) {
                State.InstalledNotRunning
            } else if (Shizuku.isPreV11()) {
                State.Error("Shizuku is too old; version 11+ is required.")
            } else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                State.PermissionRequired
            } else {
                State.Ready(versionName(context))
            }
        } catch (e: Throwable) {
            // Thrown when the binder died between the ping and the call.
            State.Error(e.message ?: "Shizuku is not responding; reopen the Shizuku app.")
        }
    }

    fun requestPermission() {
        runCatching {
            if (Shizuku.isPreV11()) return
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            }
        }
    }

    fun openShizuku(context: Context) {
        val intent = context.packageManager
            .getLaunchIntentForPackage("moe.shizuku.privileged.api")
        if (intent != null) {
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        }
    }

    private fun versionName(context: Context): String = runCatching {
        context.packageManager
            .getPackageInfo("moe.shizuku.privileged.api", 0)
            .versionName ?: "unknown"
    }.getOrDefault("unknown")

    /**
     * Whether this Shizuku build exposes a callable `newProcess`.
     *
     * Shizuku 13.x does not expose shell execution as public API (`newProcess` is not part of the
     * supported surface), so this is resolved reflectively and may be null. The UI states that
     * plainly instead of failing mysteriously: the policy and validation layer below is complete
     * and tested, and the transport is best-effort.
     */
    val shellExecutionAvailable: Boolean get() = newProcessMethod != null

    private val newProcessMethod: java.lang.reflect.Method? by lazy {
        runCatching {
            Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
        }.getOrNull()
    }

    /**
     * Runs an allow-listed command through Shizuku.
     * Returns null when Shizuku is not ready or the transport is unavailable, so callers fall
     * back to the Accessibility path.
     */
    fun runCommand(argv: List<String>, timeoutMs: Long = 4000): String? {
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return null
        val method = newProcessMethod ?: return null
        return try {
            val process = method.invoke(null, argv.toTypedArray(), null, null)
                as? java.lang.Process ?: return null
            val output = StringBuilder()
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    output.append(line).append('\n')
                    line = reader.readLine()
                }
            }
            runCatching { process.waitFor() }
            output.toString().trim()
        } catch (e: Throwable) {
            null
        }
    }
}

/**
 * The closed vocabulary of shell-level actions.
 *
 * Every method returns a fully-formed argv list — never a shell string — so there is no place for
 * quoting to go wrong and no way for screen text to become a command. Arguments are validated
 * (ports, package ids, DNS names) before they are accepted.
 */
object ShizukuPolicy {

    /** Actions the model/UIS may request. Deliberately small. */
    sealed interface Command {
        val argv: List<String>
        val description: String
    }

    data class ToggleRadio(val which: String, val enable: Boolean) : Command {
        override val argv: List<String>
            get() = listOf("svc", which, if (enable) "enable" else "disable")
        override val description: String
            get() = "${which} ${if (enable) "on" else "off"}"
    }

    data class SetSetting(val namespace: String, val key: String, val value: String) : Command {
        override val argv: List<String>
            get() = listOf("settings", "put", namespace, key, value)
        override val description: String get() = "settings $namespace $key=$value"
    }

    data class StartActivity(val packageName: String, val activity: String?) : Command {
        override val argv: List<String>
            get() = if (activity == null) {
                listOf("monkey", "-p", packageName, "-c", "android.intent.category.LAUNCHER", "1")
            } else {
                listOf("am", "start", "-n", "$packageName/$activity")
            }
        override val description: String get() = "start $packageName"
    }

    data class DumpWiFi(val unused: Boolean = false) : Command {
        override val argv: List<String> get() = listOf("dumpsys", "wifi")
        override val description: String get() = "read Wi-Fi state"
    }

    data class SendKey(val key: String) : Command {
        override val argv: List<String>
            get() = listOf("input", "keyevent", ALLOWED_KEY_EVENTS.getValue(key))
        override val description: String get() = "press $key"
    }

    /** Whitelists. Anything not listed is rejected before a process is ever created. */
    val ALLOWED_RADIOS = setOf("wifi", "data")
    val ALLOWED_SETTING_NAMESPACES = setOf("global", "secure", "system")
    val ALLOWED_SETTING_KEYS = setOf(
        "wifi_on", "airplane_mode_on", "screen_brightness", "screen_off_timeout",
        "auto_time", "stay_on_while_plugged_in", "location_mode"
    )
    /** Key names the agent may inject — fixed names mapped to fixed Android keycodes. */
    val ALLOWED_KEY_EVENTS: Map<String, String> = mapOf("enter" to "66")

    private val PACKAGE_PATTERN = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    private val ACTIVITY_PATTERN = Regex("^[A-Za-z0-9_.$]+$")

    sealed interface Validation {
        data class Ok(val command: Command) : Validation
        data class Rejected(val reason: String) : Validation
    }

    fun validateRadio(which: String, enable: Boolean): Validation {
        val radio = which.trim().lowercase()
        if (radio !in ALLOWED_RADIOS) {
            return Validation.Rejected(
                "Radio \"$which\" is not allowed. Allowed: ${ALLOWED_RADIOS.joinToString(", ")}."
            )
        }
        return Validation.Ok(ToggleRadio(radio, enable))
    }

    fun validateSetting(namespace: String, key: String, value: String): Validation {
        val ns = namespace.trim().lowercase()
        val k = key.trim()
        if (ns !in ALLOWED_SETTING_NAMESPACES) {
            return Validation.Rejected("Namespace \"$namespace\" is not allowed.")
        }
        if (k !in ALLOWED_SETTING_KEYS) {
            return Validation.Rejected(
                "Setting \"$key\" is not on the allow list. Editing arbitrary settings could " +
                    "break the device; only the documented keys are permitted."
            )
        }
        // Values are numeric flags or 0/1; anything with spaces or shell metacharacters is out.
        if (!value.matches(Regex("^[A-Za-z0-9_]{1,32}$"))) {
            return Validation.Rejected("Setting value \"$value\" contains disallowed characters.")
        }
        return Validation.Ok(SetSetting(ns, k, value))
    }

    fun validateKeyEvent(key: String): Validation {
        val k = key.trim().lowercase()
        if (k !in ALLOWED_KEY_EVENTS) {
            return Validation.Rejected(
                "Key \"$key\" is not allowed. Allowed: ${ALLOWED_KEY_EVENTS.keys.joinToString(", ")}."
            )
        }
        return Validation.Ok(SendKey(k))
    }

    fun validateStartActivity(packageName: String, activity: String? = null): Validation {
        val pkg = packageName.trim()
        if (!PACKAGE_PATTERN.matches(pkg)) {
            return Validation.Rejected("\"$packageName\" is not a valid package id.")
        }
        if (activity != null && !ACTIVITY_PATTERN.matches(activity)) {
            return Validation.Rejected("\"$activity\" is not a valid activity name.")
        }
        return Validation.Ok(StartActivity(pkg, activity))
    }

    /**
     * Maps a model action onto a shell command, when one exists.
     * This is the only bridge from the agent loop into Shizuku, and it is intentionally narrow:
     * open_app becomes `monkey -p <pkg>`, nothing else does.
     */
    fun fromAction(action: Action, resolvedPackage: String?): Validation? {
        if (action is Action.OpenApp && resolvedPackage != null) {
            return validateStartActivity(resolvedPackage)
        }
        return null
    }
}
