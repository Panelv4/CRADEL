package dev.phoneagent.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import dev.phoneagent.actions.ActionExecutor
import dev.phoneagent.actions.AppLauncher
import dev.phoneagent.observation.ActivityTracker
import dev.phoneagent.observation.UiTreeBuilder
import dev.phoneagent.observation.UiChangeSignal
import dev.phoneagent.observation.UiEventOwnership
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The control surface of the app.
 *
 * Phase 2 provides: UI tree snapshots, gestures, text input, global actions and app launching.
 * The service performs none of these on its own. Every call comes from an explicit user action
 * (the Test actions screen) or, from Phase 3, from the agent loop after policy approval.
 */
class PhoneAgentAccessibilityService : AccessibilityService() {

    /** Built lazily once the service is connected; null otherwise. */
    var treeBuilder: UiTreeBuilder? = null
        private set

    var executor: ActionExecutor? = null
        private set

    var launcher: AppLauncher? = null
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        treeBuilder = UiTreeBuilder(this)
        launcher = AppLauncher(this)
        executor = ActionExecutor(this, treeBuilder!!, launcher!!)
        Exposure.uiChanges.invalidate()
        Exposure.windowChanges.invalidate()
        Exposure.boundInstance = this
        Exposure.connectedFlow.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            e.packageName?.let { Exposure.currentPackageFlow.value = it.toString() }
            ActivityTracker.onWindowChanged(e.className?.toString())
        }
        // HUD resizes arrive as TYPE_WINDOWS_CHANGED with no package: look the owner up.
        val owner = e.packageName?.toString()
            ?: if (e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                runCatching {
                    windows.firstOrNull { it.id == e.windowId }?.root?.packageName?.toString()
                }.getOrNull()
            } else {
                null
            }
        if (UiEventOwnership.staleForTarget(
                eventPackage = owner,
                ownPackage = packageName,
                isWindowStateChange = e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                className = e.className?.toString(),
            )
        ) {
            Exposure.uiChanges.invalidate()
        }
        // Pacing wakes only on window changes of OTHER apps: our own HUD/orb redraws
        // must not look like the target app reacting to an action.
        if ((e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                e.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) &&
            e.packageName?.toString() != packageName
        ) {
            Exposure.windowChanges.invalidate()
        }
        Exposure.eventCountFlow.value += 1
        Exposure.lastEventAtFlow.value = System.currentTimeMillis()
    }

    override fun onInterrupt() {
        // STOP path: cancel any gesture that is mid-drag. Phase 4 calls this from the overlay.
        executor?.gestures?.cancelInFlight()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Exposure.uiChanges.invalidate()
        Exposure.connectedFlow.value = false
        Exposure.currentPackageFlow.value = null
        Exposure.boundInstance = null
        treeBuilder = null
        executor = null
        launcher = null
        return super.onUnbind(intent)
    }

    /** Cancels in-flight gestures. Safe to call from the UI/overlay. */
    fun emergencyStop() {
        executor?.gestures?.cancelInFlight()
    }

    /**
     * Shared read state. Nested object so the statics have a single owner that instance
     * methods above can also write to.
     */
    internal object Exposure {
        @Volatile
        var boundInstance: PhoneAgentAccessibilityService? = null

        val uiChanges = UiChangeSignal()
        val windowChanges = UiChangeSignal()
        val connectedFlow = MutableStateFlow(false)
        val currentPackageFlow = MutableStateFlow<String?>(null)
        val eventCountFlow = MutableStateFlow(0)
        val lastEventAtFlow = MutableStateFlow(0L)
    }

    companion object {
        /** Null unless the system currently has this service bound. */
        val instance: PhoneAgentAccessibilityService? get() = Exposure.boundInstance

        /** Conflated event revisions; a hint only, not a replacement for a fresh tree. */
        val uiChanges: UiChangeSignal get() = Exposure.uiChanges

        /** Window state/content changes from other apps; drives post-action waits. */
        val windowChanges: UiChangeSignal get() = Exposure.windowChanges

        val connected: StateFlow<Boolean> = Exposure.connectedFlow.asStateFlow()
        val currentPackage: StateFlow<String?> = Exposure.currentPackageFlow.asStateFlow()
        val eventCount: StateFlow<Int> = Exposure.eventCountFlow.asStateFlow()

        /** Wall-clock time of the most recent accessibility event, for the settle watcher. */
        val lastEventAt: StateFlow<Long> = Exposure.lastEventAtFlow.asStateFlow()
    }
}
