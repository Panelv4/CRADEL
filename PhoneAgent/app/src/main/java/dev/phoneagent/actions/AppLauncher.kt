package dev.phoneagent.actions

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import dev.phoneagent.tools.LookupCache
import kotlin.concurrent.thread

/**
 * Resolves "Settings", "settings", "chrome", "com.android.settings" to a launchable package.
 *
 * Deterministic shortcuts beat tapping through the launcher, so the agent prompt pushes
 * open_app/open_url whenever the target is knowable. Resolution is cached because
 * QUERY_ALL_PACKAGES still costs a few hundred ms on first call.
 */
class AppLauncher(private val context: Context) {

    data class AppEntry(val packageName: String, val label: String)

    fun installedApps(): List<AppEntry> {
        watchPackages(context.applicationContext)
        return cache.get().orEmpty()
    }

    private fun queryInstalledApps(): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        val entries = resolved.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            val label = info.loadLabel(pm).toString()
            AppEntry(pkg, label)
        }.distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
        return entries
    }

    sealed interface Resolution {
        data class Found(val packageName: String, val label: String) : Resolution
        data class Ambiguous(val candidates: List<String>) : Resolution
        data object NotFound : Resolution
    }

    fun resolve(query: String): Resolution {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return Resolution.NotFound
        val apps = installedApps()

        apps.firstOrNull { it.packageName.equals(query, ignoreCase = true) }
            ?.let { return Resolution.Found(it.packageName, it.label) }

        apps.firstOrNull { it.label.equals(query, ignoreCase = true) }
            ?.let { return Resolution.Found(it.packageName, it.label) }

        val startsWith = apps.filter { it.label.lowercase().startsWith(q) }
        if (startsWith.size == 1) {
            return Resolution.Found(startsWith[0].packageName, startsWith[0].label)
        }
        val contains = apps.filter { it.label.lowercase().contains(q) }
        if (contains.size == 1) {
            return Resolution.Found(contains[0].packageName, contains[0].label)
        }
        if (contains.size > 1) {
            return Resolution.Ambiguous(contains.take(6).map { it.label })
        }
        return Resolution.NotFound
    }

    fun launch(packageName: String): Boolean {
        val pm = context.packageManager
        val intent = pm.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun openUrl(url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun openSettings(): Boolean = launch("com.android.settings")

    /** One app list per process, invalidated by package install/remove/change. */
    private companion object {
        @Volatile
        var appContext: Context? = null
        var watching = false

        val cache = LookupCache<List<AppEntry>> {
            appContext?.let { AppLauncher(it).queryInstalledApps() }?.takeIf { it.isNotEmpty() }
        }

        @Synchronized
        fun watchPackages(app: Context) {
            appContext = app
            if (watching) return
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    cache.invalidate()
                    thread(name = "app-cache") { runCatching { cache.get() } }
                }
            }
            watching = runCatching {
                ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            }.isSuccess
        }
    }
}
