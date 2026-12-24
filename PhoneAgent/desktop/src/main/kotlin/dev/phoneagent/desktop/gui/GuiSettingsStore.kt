package dev.phoneagent.desktop.gui

import dev.phoneagent.agent.ActionSpeed
import dev.phoneagent.llm.ProviderProtocol
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Safe subset of desktop settings. API keys, tokens and personal context are never persisted. */
internal object DesktopSettingsCodec {
    private fun safeUrl(value: String): String? = runCatching {
        val uri = URI(value)
        value.takeIf { uri.scheme in setOf("http", "https") && uri.host != null && uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null }
    }.getOrNull()

    fun encode(s: GuiRunSettings): Properties = Properties().apply {
        safeUrl(s.endpoint)?.let { setProperty("endpoint", it) }
        safeUrl(s.cdpUrl)?.let { setProperty("cdpUrl", it) }
        setProperty("protocol", s.protocol.name)
        setProperty("model", s.model)
        setProperty("maxSteps", s.maxSteps.coerceIn(1, 200).toString())
        setProperty("dryRun", s.dryRun.toString())
        setProperty("surface", s.surface)
        setProperty("actionSpeed", s.actionSpeed.name)
        setProperty("floatingMark", s.floatingOrb.toString())
        setProperty("speakResults", s.speakResults.toString())
        setProperty("wakeWord", s.wakeWord.toString())
    }

    fun decode(p: Properties, fallback: GuiRunSettings): GuiRunSettings {
        fun flag(key: String, default: Boolean): Boolean = p.getProperty(key)?.toBooleanStrictOrNull() ?: default
        return fallback.copy(
            endpoint = p.getProperty("endpoint")?.let(::safeUrl) ?: fallback.endpoint,
            cdpUrl = p.getProperty("cdpUrl")?.let(::safeUrl) ?: fallback.cdpUrl,
            protocol = ProviderProtocol.entries.firstOrNull { it.name == p.getProperty("protocol") } ?: fallback.protocol,
            model = p.getProperty("model")?.takeIf { it.isNotBlank() && it.length <= 256 } ?: fallback.model,
            maxSteps = p.getProperty("maxSteps")?.toIntOrNull()?.takeIf { it in 1..200 } ?: fallback.maxSteps,
            dryRun = flag("dryRun", fallback.dryRun),
            surface = p.getProperty("surface")?.takeIf { it in setOf("stub", "cdp", "uia", "ax") } ?: fallback.surface,
            actionSpeed = ActionSpeed.entries.firstOrNull { it.name == p.getProperty("actionSpeed") } ?: fallback.actionSpeed,
            floatingOrb = flag("floatingMark", fallback.floatingOrb),
            speakResults = flag("speakResults", fallback.speakResults),
            wakeWord = flag("wakeWord", fallback.wakeWord),
        )
    }
}

/** Optional on-disk settings; credentials remain in memory only. Disk I/O never blocks the EDT. */
class GuiSettingsStore(initial: GuiRunSettings = GuiRunSettings(), private val file: File? = null) {
    private val writer = if (file != null) Executors.newSingleThreadExecutor { r ->
        Thread(r, "cradel-settings-writer").apply { isDaemon = true }
    } else null
    private val _value = MutableStateFlow(load(initial))
    val flow: StateFlow<GuiRunSettings> = _value.asStateFlow()
    val value: GuiRunSettings get() = _value.value

    @Synchronized
    fun update(transform: (GuiRunSettings) -> GuiRunSettings) {
        _value.update(transform)
        val snapshot = _value.value
        val destination = file ?: return
        writer?.execute {
            try {
                destination.absoluteFile.parentFile.mkdirs()
                val parent = destination.absoluteFile.parentFile.toPath()
                val temp = Files.createTempFile(parent, "settings-", ".tmp")
                try {
                    Files.newOutputStream(temp).use { DesktopSettingsCodec.encode(snapshot).store(it, "CRADEL desktop settings (no credentials)") }
                    try {
                        Files.move(temp, destination.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                    } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                        Files.move(temp, destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                } finally {
                    Files.deleteIfExists(temp)
                }
            } catch (e: Exception) {
                System.err.println("Could not save desktop settings: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun load(default: GuiRunSettings): GuiRunSettings {
        val source = file ?: return default
        return runCatching {
            if (!source.isFile || source.length() > 64 * 1024) return default
            val properties = Properties()
            source.inputStream().use(properties::load)
            DesktopSettingsCodec.decode(properties, default)
        }.getOrElse { default }
    }
}
