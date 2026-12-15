package dev.phoneagent.desktop.context

/**
 * Context view over the active browser tab (Stage 0 CDP substrate).
 *
 * Permission posture: **user opt-in** — the default registry entry for this
 * provider is deny (no entry at all), and even when granted the record is
 * capped to URL/title/structural excerpt (never page text bodies, never
 * screenshots — data minimization, directive §4).
 */
class CdpBrowserProvider(
    private val permissions: ContextPermissionRegistry,
    private val source: () -> BrowserTabSource?,
    override val id: String = ID,
    private val ttlMs: Long = 30_000,
    private val maxExcerptChars: Int = 500,
) : ContextProvider {

    override fun get(nowMs: Long): ContextRecord =
        permissions.recordFor(id, nowMs, ttlMs) { permission ->
            val tab = source() ?: return@recordFor null
            if (!inScope(tab.host, permission)) return@recordFor null
            ContextPayload.BrowserTab(
                url = tab.url,
                title = tab.title,
                excerpt = tab.tree.take(maxExcerptChars),
                nodeCount = tab.nodeCount,
            )
        }

    companion object {
        const val ID = "browser"
    }
}

/** What the surface can honestly expose about the current tab. */
data class BrowserTabSource(
    val url: String,
    val title: String,
    /** Host used for scope/exclusion checks (from the observation). */
    val host: String,
    /** Observed structural tree (the "DOM excerpt" substrate). */
    val tree: String,
    val nodeCount: Int,
)
