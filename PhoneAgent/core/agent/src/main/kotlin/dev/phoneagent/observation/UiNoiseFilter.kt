package dev.phoneagent.observation

/**
 * Drops system-chrome (status/navigation bar, clock) and CRADEL overlay windows
 * before the tree is flattened. The focused window is always kept, so a pulled
 * notification shade or CRADEL's own activity stays readable when it IS the target.
 */
object UiNoiseFilter {
    private const val SYSTEM_UI = "com.android.systemui"

    fun filterRoots(roots: List<UiNode>, ownPackage: String, focusedPackage: String?): List<UiNode> =
        roots.filter {
            it.packageName == focusedPackage ||
                (it.packageName != SYSTEM_UI && it.packageName != ownPackage)
        }.ifEmpty { roots }
}
