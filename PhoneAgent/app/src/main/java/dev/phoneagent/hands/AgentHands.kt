package dev.phoneagent.hands

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Android-side owner of the hands overlay. Glue between [HandsBus] (real performed
 * actions) and [HandsOverlayController] (the transparent window over the controlled
 * screen).
 *
 * Lifecycle, driven ONLY by real run transitions:
 *  - [onRunStarted] — a real agent run began: attach the (invisible, non-touchable)
 *    overlay window. Hands stay hidden until the first real action arrives ("idle:
 *    hands disappear or remain hidden").
 *  - every real action event — the hands perform that action's own animation, over the
 *    real coordinates the action used.
 *  - [onRunFinished] — the real run ended: play the natural retraction, then detach.
 *
 * Threading: events arrive on the agent's thread; everything is posted to the main
 * thread. The emitting thread is never blocked and never waits for animation.
 */
object AgentHands {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var controller: HandsOverlayController? = null
    private var appContext: Context? = null
    private var listener: ((HandActionEvent) -> Unit)? = null

    /** Test seam: true while the overlay window is attached. */
    val isAttached: Boolean get() = controller?.isShowing == true

    /** Called when a real agent run starts (AgentService.startRun). */
    fun onRunStarted(context: Context) {
        val app = context.applicationContext
        mainHandler.post {
            appContext = app
            ensureListener()
            controller = controller ?: HandsOverlayController(app).also { it.attach() }
            // A run starting is not itself an action: hands remain hidden until the
            // agent actually does something.
            controller?.onHandsEvent(HandEvents.idle())
        }
    }

    /** Called when the real run finishes for any reason (AgentService). */
    fun onRunFinished() {
        mainHandler.post {
            // Real completion: hands retract naturally, then the window detaches itself.
            controller?.onHandsEvent(HandEvents.complete())
            val finishing = controller
            mainHandler.postDelayed({
                if (controller === finishing) {
                    finishing?.detach()
                    controller = null
                }
            }, COMPLETE_LINGER_MS)
        }
    }

    /** Safety: force-detach without animation (service destroyed, permission revoked). */
    fun detachNow() {
        mainHandler.post {
            controller?.detach()
            controller = null
        }
    }

    /**
     * Listen for real action events even before any run is announced (e.g. actions run
     * through the accessibility service directly). The overlay only attaches when the
     * first REAL action event arrives — never before.
     */
    private fun ensureListener() {
        if (listener != null) return
        val l: (HandActionEvent) -> Unit = { event ->
            mainHandler.post { handleEvent(event) }
        }
        listener = l
        HandsBus.addListener(l)
    }

    private fun handleEvent(event: HandActionEvent) {
        val context = appContext ?: return
        if (event.kind == HandActionKind.IDLE) {
            controller?.onHandsEvent(event)
            return
        }
        val active = controller ?: HandsOverlayController(context).also {
            it.attach()
            controller = it
        }
        active.onHandsEvent(event, SystemClock.uptimeMillis())
    }

    /** How long the natural retraction stays visible before the window detaches. */
    private const val COMPLETE_LINGER_MS = 340L
}
