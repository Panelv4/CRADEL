package dev.phoneagent.observation

/**
 * Decides whether a platform UI event can make the TARGET app's snapshot stale.
 * CRADEL's own redraws (the "Acting…" HUD, the orb) cannot; one of its
 * activities coming to the front replaces the target and therefore does.
 */
object UiEventOwnership {
    fun staleForTarget(
        eventPackage: String?,
        ownPackage: String,
        isWindowStateChange: Boolean,
        className: String?,
    ): Boolean = eventPackage != ownPackage ||
        (isWindowStateChange && className?.endsWith("Activity") == true)
}
