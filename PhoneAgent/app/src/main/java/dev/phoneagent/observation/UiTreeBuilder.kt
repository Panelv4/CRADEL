package dev.phoneagent.observation

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import dev.phoneagent.service.PhoneAgentAccessibilityService

/**
 * Walks the live accessibility tree and produces an Android-free [UiNode] mirror.
 *
 * Safety-relevant behaviour:
 *  - Password fields are never read (text is dropped for password nodes).
 *  - The walk is depth- and count-bounded so a pathological tree can't hang the loop.
 *  - Nodes are addressed by DFS index ("n0"...) and the same ids are reused by
 *    [NodeIndex] so an action can be resolved back to the real AccessibilityNodeInfo.
 */
class UiTreeBuilder(private val service: PhoneAgentAccessibilityService) {

    private val tmpRect = Rect()

    /** Live nodes captured during the most recent successful snapshot, keyed by nodeId. */
    var lastIndex: Map<String, AccessibilityNodeInfo> = emptyMap()
        private set

    data class Snapshot(
        val root: UiNode?,
        val packageName: String?,
        val activityName: String?,
        val flat: UiTreeFormatter.Result,
        val passwordFieldsPresent: Boolean
    ) {
        val nodeCount: Int get() = flat.nodes.size
        val hash: String get() = flat.hash
    }

    fun snapshot(maxNodes: Int = UiTreeFormatter.DEFAULT_MAX_NODES): Snapshot {
        val windows = activeRoots()
        val roots = windows.map { it.first }
        if (roots.isEmpty()) {
            lastIndex = emptyMap()
            return Snapshot(null, null, null, UiTreeFormatter.flatten(null), false)
        }

        val index = HashMap<String, AccessibilityNodeInfo>()
        var counter = 0
        var passwordSeen = false
        val screen = service.getSystemService(android.view.WindowManager::class.java)
            .maximumWindowMetrics.bounds

        fun build(node: AccessibilityNodeInfo, depth: Int): UiNode? {
            if (depth > MAX_DEPTH || counter >= MAX_NODES_HARD) return null

            // Every AccessibilityNodeInfo getter is an IPC round-trip to the system
            // server — read each property exactly once and reuse the local.
            val cls = node.className?.toString().orEmpty()
            val isPassword = node.isPassword ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    node.inputType and android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD != 0)

            if (isPassword) passwordSeen = true

            node.getBoundsInScreen(tmpRect)
            val bounds = Rect2(tmpRect.left, tmpRect.top, tmpRect.right, tmpRect.bottom)
            val visibleToUser = node.isVisibleToUser
            val intersectsScreen = !bounds.isEmpty && Rect.intersects(tmpRect, screen)
            // Off-screen nodes cannot receive a gesture, so they are not addressable.
            val isVisible = visibleToUser && intersectsScreen
            val childCount = node.childCount
            // A fully off-screen subtree can hold nothing visible or gestureable:
            // skip it entirely (pure rule, JVM-tested in ScrapePlanTest).
            if (dev.phoneagent.observation.ScrapePlan.pruneSubtree(
                    visibleToUser = visibleToUser,
                    boundsEmpty = bounds.isEmpty,
                    intersectsScreen = intersectsScreen,
                )
            ) return null
            // An invisible leaf contributes nothing (password check is already done).
            if (!isVisible && childCount == 0) return null

            // Hidden nodes still get walked (their children may be visible), but only
            // visible+bounded nodes are addressable, because a gesture needs a point.
            val id = if (isVisible) "n${counter++}" else ""
            if (isVisible) {
                index[id] = node
            }

            val childNodes = ArrayList<UiNode>(childCount)
            for (i in 0 until childCount) {
                val child = try {
                    node.getChild(i)
                } catch (_: Exception) {
                    null
                } ?: continue
                build(child, depth + 1)?.let { childNodes.add(it) }
            }

            if (!isVisible) {
                // Collapse invisible wrappers: return a synthetic unit only if it has children
                // so the formatter can still reach them.
                return if (childNodes.isEmpty()) null else UiNode(
                    nodeId = "",
                    className = cls,
                    bounds = bounds,
                    clickable = false,
                    enabled = node.isEnabled,
                    packageName = node.packageName?.toString(),
                    children = childNodes
                )
            }

            return UiNode(
                nodeId = id,
                className = cls,
                // Password text is dropped entirely, never sent anywhere.
                text = if (isPassword) null else node.text?.toString(),
                contentDescription = if (isPassword) null else node.contentDescription?.toString(),
                resourceId = node.viewIdResourceName,
                bounds = bounds,
                clickable = node.isClickable,
                editable = node.isEditable,
                scrollable = node.isScrollable,
                checkable = node.isCheckable,
                checked = node.isChecked,
                enabled = node.isEnabled,
                selected = node.isSelected,
                focused = node.isFocused,
                packageName = node.packageName?.toString(),
                children = childNodes
            )
        }

        // Prefer the root that belongs to the focused window, else the first with content.
        // Looked up once: rootInActiveWindow is an IPC call.
        val focused = focusedPackage()
        val ordered = windows.sortedByDescending { it.first.packageName?.toString() == focused }
        // Every window is walked (password detection stays global); only then is
        // status-bar / overlay noise dropped from what the model and policy read.
        val overlays = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<UiNode, Boolean>())
        val built = ordered.mapNotNull { (info, overlay) ->
            build(info, 0)?.also { if (overlay) overlays.add(it) }
        }
        val syntheticChildren = UiNoiseFilter.filterRoots(built, service.packageName, focused) { it in overlays }

        val synthetic = if (syntheticChildren.size == 1) {
            syntheticChildren.first()
        } else {
            // P6: the synthetic wrapper is never addressable — it must NOT take "n0",
            // which the counter already gave to the first visible node (a duplicate id
            // would let tap_node resolve to the wrong node). "" matches the legal
            // non-addressable convention used for invisible wrappers.
            UiNode(nodeId = "", className = "WindowRoot", children = syntheticChildren)
        }

        val flat = UiTreeFormatter.flatten(synthetic, maxNodes)
        val violations = TreeValidator.violations(synthetic, flat)
        if (violations.isNotEmpty()) {
            // P6 fail-closed: a structurally invalid tree must never be addressable.
            // The run takes the same honest "no readable content" path as an empty
            // screen instead of tapping through corrupt ids/bounds. The password
            // flag stays conservative (we cannot prove the screen is password-free).
            lastIndex = emptyMap()
            return Snapshot(
                root = null,
                packageName = null,
                activityName = null,
                flat = UiTreeFormatter.flatten(null),
                passwordFieldsPresent = passwordSeen
            )
        }
        // Filtered windows (CRADEL's orb/banner) must not be tappable by a guessed id.
        lastIndex = index.filterKeys(UiNoiseFilter.nodeIds(synthetic)::contains)

        return Snapshot(
            root = synthetic,
            packageName = synthetic.packageName ?: syntheticChildren.firstOrNull()?.packageName,
            activityName = currentActivityName(),
            flat = flat,
            passwordFieldsPresent = passwordSeen
        )
    }

    /** Window roots, each with "is an overlay" (any window that is not an app window). */
    private fun activeRoots(): List<Pair<AccessibilityNodeInfo, Boolean>> {
        val out = ArrayList<Pair<AccessibilityNodeInfo, Boolean>>()
        try {
            service.windows.forEach { window ->
                if (window.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    // The IME tree is useful for finding the keyboard, but it is noisy at the
                    // top level; include it after app windows instead of skipping it.
                }
                window.root?.let {
                    out.add(it to (window.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION))
                }
            }
        } catch (_: Exception) {
            // Some OEMs throw when windows are queried during a transition.
        }
        if (out.isEmpty()) {
            service.rootInActiveWindow?.let { out.add(it to false) }
        }
        return out
    }

    private fun focusedPackage(): String? =
        service.rootInActiveWindow?.packageName?.toString()

    private fun currentActivityName(): String? = ActivityTracker.current()

    companion object {
        private const val MAX_DEPTH = 40
        private const val MAX_NODES_HARD = 2000

        /** Cheap "is this app showing a secure window" signal, used by the policy layer later. */
        fun hasSecureFlag(context: Context): Boolean = false
    }
}

/** Tracks the foreground activity name from TYPE_WINDOW_STATE_CHANGED events. */
object ActivityTracker {
    @Volatile private var activity: String? = null

    fun onWindowChanged(className: String?) {
        if (!className.isNullOrBlank()) activity = className
    }

    fun current(): String? = activity
}
