package dev.phoneagent.observation

/** Minimal, Android-free rectangle so the tree model can be unit tested on the JVM. */
data class Rect2(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val area: Long get() = width.toLong() * height.toLong()
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

/**
 * A snapshot of one accessibility node. This is the Android-free mirror of
 * AccessibilityNodeInfo; the builder lives in [UiTreeBuilder] (Android side) and the
 * formatter/hasher here are pure so they can be tested without an emulator.
 *
 * [nodeId] is assigned at build time in DFS order ("n0", "n1", ...) and is what the model
 * and the test screen use to address a node later.
 */
data class UiNode(
    val nodeId: String,
    val className: String,
    val text: String? = null,
    val contentDescription: String? = null,
    val resourceId: String? = null,
    val bounds: Rect2 = Rect2(0, 0, 0, 0),
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val selected: Boolean = false,
    val focused: Boolean = false,
    val packageName: String? = null,
    val children: List<UiNode> = emptyList()
) {
    /** Short class name for compact prompts: androidx.appcompat.widget.AppCompatButton -> Button. */
    val simpleClass: String get() = className.substringAfterLast('.')

    /** Lazily computed best human label for this node. */
    val label: String?
        get() = text?.takeIf { it.isNotBlank() }
            ?: contentDescription?.takeIf { it.isNotBlank() }

    /** Resource id without the package prefix: com.android.settings:id/search -> search. */
    val shortResourceId: String?
        get() = resourceId?.substringAfter(":id/")?.takeIf { it.isNotBlank() }
}
