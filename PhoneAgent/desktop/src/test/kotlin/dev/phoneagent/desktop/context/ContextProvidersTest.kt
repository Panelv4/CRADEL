package dev.phoneagent.desktop.context

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * CHECKPOINT 2 gate (directive §4/§5 / AC1): permission-aware providers with
 * explicit freshness. The three mandatory properties — no permission ⇒ empty
 * record, stale ⇒ never current, revocation mid-run — each have a dedicated
 * test, plus scope/exclusion/share-policy behavior per provider.
 */
class ContextProvidersTest {

    private val now = 1_000_000L
    private val registry = ContextPermissionRegistry()

    private fun grantBrowser(scope: Set<String> = emptySet(), exclusions: Set<String> = emptySet(), share: SharePolicy = SharePolicy.AGENT_VISIBLE) {
        registry.set(
            ContextPermission(
                providerId = CdpBrowserProvider.ID,
                observe = true,
                scope = scope,
                exclusions = exclusions,
                sharePolicy = share,
            ),
        )
    }

    private val tabSource = {
        BrowserTabSource(
            url = "http://shop.local/checkout",
            title = "Checkout",
            host = "shop.local",
            tree = "n0 input \"Card number\" [100,100][400,140] edit",
            nodeCount = 1,
        )
    }

    // ----------------------------------------------------------- AC1: deny by default

    @Test
    fun `no permission anywhere yields empty records for every provider`() {
        val browser = CdpBrowserProvider(registry, tabSource)
        val task = TaskStateProvider(registry) {
            TaskStateView("t", 3, "running", "shop.local")
        }
        val workspace = WorkspaceProvider(registry, File("."))

        for (provider in listOf<ContextProvider>(browser, task, workspace)) {
            val record = provider.get(now)
            assertTrue(record.isEmpty, "${provider.id} leaked data without permission")
            assertFalse(record.isCurrent(now), "empty record must never be current")
            assertEquals(ContextPayload.None, record.payload)
        }
    }

    @Test
    fun `observe=false is as deny as a missing entry`() {
        registry.set(ContextPermission(providerId = CdpBrowserProvider.ID, observe = false))
        val record = CdpBrowserProvider(registry, tabSource).get(now)
        assertTrue(record.isEmpty)
    }

    // ------------------------------------------------------------- §5: freshness

    @Test
    fun `stale record is never current`() {
        grantBrowser()
        val record = CdpBrowserProvider(registry, tabSource).get(now)
        assertFalse(record.isEmpty)
        assertTrue(record.isCurrent(now))
        assertTrue(record.isCurrent(now + record.ttlMs), "inclusive boundary is current")
        assertFalse(
            record.isCurrent(now + record.ttlMs + 1),
            "expired record must never answer current (§5)",
        )
        // Future-dated (clock skew) also refuses to be current.
        assertFalse(record.isCurrent(now - 1))
    }

    // --------------------------------------------------- revocation mid-run

    @Test
    fun `revocation stops serving data from its timestamp onward`() {
        grantBrowser()
        val provider = CdpBrowserProvider(registry, tabSource)
        assertFalse(provider.get(now).isEmpty, "precondition: granted")

        registry.revoke(CdpBrowserProvider.ID, atMs = now + 500)
        assertTrue(provider.get(now + 499).isEmpty.not(), "still valid before revoke")
        val after = provider.get(now + 500)
        assertTrue(after.isEmpty, "revoked provider must serve empty")
        assertFalse(after.isCurrent(now + 500))
    }

    // -------------------------------------------------- scope / exclusions

    @Test
    fun `browser scope and exclusions gate the tab payload`() {
        grantBrowser(scope = setOf("shop.local"))
        val provider = CdpBrowserProvider(registry, tabSource)
        assertFalse(provider.get(now).isEmpty, "in-scope host passes")

        registry.set(
            ContextPermission(
                providerId = CdpBrowserProvider.ID,
                observe = true,
                scope = setOf("other.example"),
            ),
        )
        assertTrue(provider.get(now).isEmpty, "out-of-scope host denied")

        registry.set(
            ContextPermission(
                providerId = CdpBrowserProvider.ID,
                observe = true,
                exclusions = setOf("shop.local"),
            ),
        )
        assertTrue(provider.get(now).isEmpty, "exclusion beats empty scope")
    }

    // -------------------------------------------------------- share policy

    @Test
    fun `share policy travels with the record`() {
        grantBrowser(share = SharePolicy.LOCAL_ONLY)
        val local = CdpBrowserProvider(registry, tabSource).get(now)
        assertEquals(SharePolicy.LOCAL_ONLY, local.sharePolicy)

        grantBrowser(share = SharePolicy.AGENT_VISIBLE)
        val visible = CdpBrowserProvider(registry, tabSource).get(now)
        assertEquals(SharePolicy.AGENT_VISIBLE, visible.sharePolicy)

        // Denied records inherit whatever policy was configured (still no data).
        registry.set(ContextPermission(providerId = CdpBrowserProvider.ID, observe = false, sharePolicy = SharePolicy.AGENT_VISIBLE))
        val denied = CdpBrowserProvider(registry, tabSource).get(now)
        assertTrue(denied.isEmpty)
        assertEquals(SharePolicy.AGENT_VISIBLE, denied.sharePolicy)
    }

    // -------------------------------------------------------------- providers

    @Test
    fun `browser payload carries url title and capped excerpt`() {
        grantBrowser()
        val longTree = "x".repeat(5_000)
        val provider = CdpBrowserProvider(registry, { tabSource().copy(tree = longTree) })
        val record = provider.get(now)
        val tab = record.payload as ContextPayload.BrowserTab
        assertEquals("http://shop.local/checkout", tab.url)
        assertEquals("Checkout", tab.title)
        assertEquals(500, tab.excerpt.length, "excerpt must be capped")
        assertEquals(1, tab.nodeCount)
        assertTrue(record.isCurrent(now))
    }

    @Test
    fun `browser with no observation yet is empty, not an error`() {
        grantBrowser()
        val record = CdpBrowserProvider(registry, { null }).get(now)
        assertTrue(record.isEmpty)
    }

    @Test
    fun `task state provider mirrors the snapshot when permitted`() {
        registry.set(
            ContextPermission(providerId = TaskStateProvider.ID, observe = true),
        )
        val provider = TaskStateProvider(registry) {
            TaskStateView("tap buy", 4, "running", "shop.local")
        }
        val state = provider.get(now).payload as ContextPayload.TaskState
        assertEquals("tap buy", state.task)
        assertEquals(4, state.stepCount)
        assertEquals("running", state.status)
        assertEquals("shop.local", state.currentPackage)

        val gone = TaskStateProvider(registry) { null }.get(now)
        assertTrue(gone.isEmpty, "absent snapshot ⇒ empty, never invented state")
    }

    @Test
    fun `workspace provider reports root and git branch without indexing files`() {
        val dir = Files.createTempDirectory("ctx-ws").toFile()
        try {
            registry.set(
                ContextPermission(providerId = WorkspaceProvider.ID, observe = true),
            )
            val provider = WorkspaceProvider(registry, dir)
            val payload = provider.get(now).payload as ContextPayload.Workspace
            assertEquals(dir.canonicalPath, payload.rootPath)
            assertNull(payload.gitBranch, "no .git ⇒ no branch (no invention)")
            assertNull(payload.gitDirty)

            // Fake a repo checkout: branch comes from .git/HEAD alone.
            val gitDir = File(dir, ".git").apply { mkdirs() }
            File(gitDir, "HEAD").writeText("ref: refs/heads/feature-ctx\n")
            val withBranch = provider.get(now).payload as ContextPayload.Workspace
            assertEquals("feature-ctx", withBranch.gitBranch)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `workspace scope uses path prefixes and exclusions win`() {
        val dir = Files.createTempDirectory("ctx-scope").toFile()
        try {
            registry.set(
                ContextPermission(
                    providerId = WorkspaceProvider.ID,
                    observe = true,
                    scope = setOf("/nonexistent/root"),
                ),
            )
            val provider = WorkspaceProvider(registry, dir)
            assertTrue(provider.get(now).isEmpty, "root outside scope denied")

            registry.set(
                ContextPermission(
                    providerId = WorkspaceProvider.ID,
                    observe = true,
                    exclusions = setOf(dir.canonicalPath),
                ),
            )
            assertTrue(provider.get(now).isEmpty, "excluded root denied")
        } finally {
            dir.deleteRecursively()
        }
    }
}
