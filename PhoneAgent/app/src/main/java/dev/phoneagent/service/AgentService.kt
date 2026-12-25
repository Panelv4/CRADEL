package dev.phoneagent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import dev.phoneagent.MainActivity
import dev.phoneagent.R
import dev.phoneagent.agent.AgentRuntime
import dev.phoneagent.agent.RunSnapshot
import dev.phoneagent.agent.RunStatus
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.data.AppSettings
import dev.phoneagent.data.PersistedRun
import dev.phoneagent.data.RunStateStore
import dev.phoneagent.data.RunTransitions
import dev.phoneagent.llm.runRefusal
import java.util.UUID
import kotlinx.coroutines.flow.first
import dev.phoneagent.llm.LocalOnlyPolicy
import dev.phoneagent.policy.AppPolicyEngine
import dev.phoneagent.hands.AgentHands
import dev.phoneagent.ui.stop.StopStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service that hosts a run.
 *
 * Responsibilities (Phase 4):
 *  - keep the process alive with a notification that carries STOP,
 *  - hold a PARTIAL_WAKE_LOCK only while a run is active,
 *  - own the floating overlay and mirror the run status into it,
 *  - fan a STOP from any surface (notification, overlay, run screen) into the run.
 *
 * It performs no model calls or gestures itself; that is [AgentRuntime].
 */
class AgentService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var overlay: OverlayController? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var observeJob: Job? = null
    private var stopJob: Job? = null

    /** P3-2: persisted active-run record (G6/R5); null until a run starts. */
    private var runStore: RunStateStore? = null
    private var activeRun: PersistedRun? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        runStore = RunStateStore(this)
        // P3-4: enforce audit retention once per service life (cheap; only when over cap).
        scope.launch {
            runCatching { dev.phoneagent.data.AuditLog(this@AgentService).pruneRetention() }
        }
        stopJob = scope.launch {
            StopStore.stopEvents.collectLatest {
                if (StopStore.isStopRequested()) {
                    AgentRuntime.stop()
                    overlay?.setStatus("Stopped")
                    updateNotification("Stopped by you")
                    teardownShortly()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                StopStore.requestStop()
                AgentRuntime.stop()
                // STOP pauses autopilot until the user re-engages (new task or toggle).
                dev.phoneagent.agent.Autopilot.suspended = true
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                StopStore.requestPause()
                return START_STICKY
            }
            ACTION_RESUME -> {
                startForeground(NOTIFICATION_ID, buildNotification("Resuming…"))
                resumePersistedRun()
            }
            ACTION_START -> {
                startForeground(NOTIFICATION_ID, buildNotification("Starting…"))
                startRun(intent)
            }
            else -> {
                // Sticky restart (process death): a null/blank task is NOT a fresh "Idle" —
                // it is the moment R5/G5 apply: check for a record that was live when we died.
                startForeground(NOTIFICATION_ID, buildNotification("Running"))
                if (intent?.getStringExtra(EXTRA_TASK).isNullOrBlank()) {
                    handleStickyRestart()
                } else {
                    startRun(intent)
                }
            }
        }
        return START_STICKY
    }

    /**
     * P3-2 (D21/D22): the service restarted without a task — if the persisted record
     * claims a live run, transition it to INTERRUPTED and surface a Resume affordance.
     * Resume never happens automatically; the user taps it (D22).
     */
    private fun handleStickyRestart() {
        val store = runStore ?: return
        scope.launch {
            val record = store.load()
            if (record == null) {
                if (maybeStartAutopilot()) return@launch
                updateNotification("Idle")
                return@launch
            }
            val interrupted = RunTransitions.interruptIfActive(record, System.currentTimeMillis())
            if (interrupted != record) {
                store.save(interrupted)
            }
            if (RunTransitions.canResume(interrupted)) {
                val line = "Interrupted: ${interrupted.task.take(40)}"
                updateNotification(line, resumable = interrupted)
            } else if (maybeStartAutopilot()) {
                return@launch
            } else {
                updateNotification("Idle")
            }
        }
    }

    /**
     * Process death with autopilot armed: come straight back up as the survey run
     * (unless STOP paused it). Returns true when a run was started instead of "Idle".
     */
    private suspend fun maybeStartAutopilot(): Boolean {
        val s = runCatching { PhoneAgentApp.instance.settings.settings.first() }.getOrNull()
        if (s?.autopilot != true || dev.phoneagent.agent.Autopilot.suspended) return false
        if (AgentRuntime.isRunning) return true
        startRun(
            Intent(this, AgentService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_TASK, dev.phoneagent.agent.Autopilot.IDLE_TASK)
                .putExtra(EXTRA_IDLE, true)
        )
        return true
    }

    /** P3-2 (D20/D22): user tapped Resume — re-issue the persisted task from step 0. */
    private fun resumePersistedRun() {
        val store = runStore ?: return
        scope.launch {
            val record = store.load()
            if (record == null || !RunTransitions.canResume(record)) {
                updateNotification("Idle")
                return@launch
            }
            val resumed = RunTransitions.forResume(record, System.currentTimeMillis())
            store.save(resumed)
            updateNotification("Resuming (try ${resumed.resumeCount})…")
            startRun(
                Intent(this@AgentService, AgentService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_TASK, resumed.task),
                base = resumed,
            )
        }
    }

    /** Ensures onRunFinished handles each finished run exactly once. */
    @Volatile
    private var terminalHandled = false

    private fun startRun(intent: Intent?, base: PersistedRun? = null) {
        val task = intent?.getStringExtra(EXTRA_TASK).orEmpty()
        val idle = intent?.getBooleanExtra(EXTRA_IDLE, false) ?: false
        if (task.isBlank()) {
            updateNotification("Idle")
            return
        }
        // Refresh the wake lock so always-on autopilot sessions are not cut off by
        // the per-acquisition 1 h cap from the first run.
        releaseWakeLock()
        acquireWakeLock()
        overlay = OverlayController(this).also { controller ->
            controller.onStop = { StopStore.requestStop() }
            controller.onUserTouch = {
                // A human grabbing the phone mid-run is a pause signal, not a stop.
                overlay?.setStatus("Paused — you touched the screen")
                StopStore.requestPause()
            }
            controller.show(
                if (base != null && base.resumeCount > 0) {
                    "Resumed (try ${base.resumeCount}): ${task.take(30)}"
                } else {
                    "Starting: ${task.take(40)}"
                }
            )
        }

        // Miniature hands: a real run is starting. The window attaches hidden and
        // non-touchable; hands only become visible when the agent really acts.
        AgentHands.onRunStarted(this)

        // P5: a second start while one is running is refused by AgentRuntime.start,
        // but the overlay/collector would still be replaced — cancel the previous
        // collector first so render()/persistIfChanged() can never run twice.
        observeJob?.cancel()
        observeJob = scope.launch {
            AgentRuntime.state.collectLatest { snapshot -> render(snapshot) }
        }

        scope.launch {
            // Autopilot starts are no-ops while any run is live: an idle survey is
            // already doing the job, and a user task keeps priority (the survey
            // relaunches automatically when the task finishes).
            if (idle && AgentRuntime.isRunning) return@launch
            // A real task preempts an idle survey: stop it, then take over. Wait for the
            // stopped run to actually release (event-driven on the run state flow) up to
            // the old fixed 800 ms cap — returns in milliseconds instead of always sleeping.
            if (!idle && AgentRuntime.isRunning && AgentRuntime.isIdleRun) {
                AgentRuntime.stop()
                kotlinx.coroutines.withTimeoutOrNull(800) {
                    AgentRuntime.state.first { !it.isActive }
                }
            }
            // Re-engaging with a real task clears a STOP pause.
            if (!idle) dev.phoneagent.agent.Autopilot.suspended = false

            val repo = PhoneAgentApp.instance.settings
            // P2-1: the registry is the source of truth for endpoint/model; the legacy
            // single slot seeds it on first run (migration is behavior-preserving).
            repo.ensureProviders()
            val settings: AppSettings = repo.settings.first()

            // P6-1 (G1/D4): honest refusal — the in-process engine is not in this build,
            // so a run must not start and pretend otherwise (mirrors the blocked-endpoint
            // pattern below: notify, stop, never reach the loop).
            val engineRefusal = dev.phoneagent.agent.BackendSelector.refusal(settings)
            if (engineRefusal != null) {
                updateNotification(
                    if (settings.backendKind == dev.phoneagent.llm.BackendKind.CHATGPT_PLAN) {
                        "ChatGPT: reconnect in Settings → Account"
                    } else {
                        "On-device engine: not in this build"
                    },
                )
                stopSelf()
                return@launch
            }
            val active = repo.activeProvider.first()
            val effective = settings.copy(baseUrl = active.baseUrl, modelName = active.modelName)
            val key = PhoneAgentApp.instance.keys.loadApiKey(active.id)

            if (LocalOnlyPolicy.check(effective.baseUrl, effective.localOnly) is
                dev.phoneagent.llm.EndpointVerdict.Blocked
            ) {
                updateNotification("Endpoint blocked by settings")
                stopSelf()
                return@launch
            }

            // The policy engine is rebuilt per run so a settings change takes effect next run.
            AppPolicyEngine.configure(
                AppPolicyEngine.configFrom(effective, taskText = task)
            )
            AgentRuntime.policy = AppPolicyEngine

            // P3-2: persist the run BEFORE it can die with the process (R5). `base`
            // carries resumeCount when this start is a Resume (D20).
            val now = System.currentTimeMillis()
            activeRun = base ?: PersistedRun(
                taskId = UUID.randomUUID().toString(),
                task = task,
                status = RunStatus.RUNNING.name,
                startedAtMs = now,
                updatedAtMs = now,
                providerId = active.id,
            )
            // Reset LAST: a preempt-stop above may have just handled the previous
            // run's terminal transition, and that handling must not be undone —
            // only the run about to begin gets a fresh "not yet handled" flag.
            terminalHandled = false
            val started = AgentRuntime.start(
                this@AgentService, task, effective, key, provider = active, idle = idle
            )
            val record = if (started) {
                activeRun
            } else {
                // An idle run that cannot start (accessibility gone) would otherwise
                // spin: pause autopilot and say so in chat instead.
                if (idle) {
                    dev.phoneagent.agent.Autopilot.suspended = true
                    appendChatNotice(
                        "Autopilot couldn't start — enable the Accessibility service " +
                            "(and the overlay for STOP) in Setup. Paused until you turn " +
                            "it back on."
                    )
                }
                activeRun?.copy(
                    status = RunStatus.FAILED.name,
                    lastError = "Could not start the run (service not ready).",
                    updatedAtMs = System.currentTimeMillis(),
                    endedAtMs = System.currentTimeMillis(),
                )
            }
            if (record != null) {
                activeRun = record
                runStore?.save(record)
            }
        }
    }

    /** P3-2: status/step/error transitions only — equality-guarded, never per frame. */
    private fun persistIfChanged(snapshot: RunSnapshot) {
        val base = activeRun ?: return
        val store = runStore ?: return
        val next = RunTransitions.updateFromSnapshot(
            base = base,
            status = snapshot.status,
            step = snapshot.stepCount,
            lastError = snapshot.lastError,
            nowMs = System.currentTimeMillis(),
        ) ?: return
        activeRun = next
        store.save(next)
    }

    private fun render(snapshot: RunSnapshot) {
        // Cross-module smart-cast note: RunSnapshot now lives in :core:agent, so
        // `snapshot.lastThought` can't be smart-cast here — bind it locally first.
        val thought = snapshot.lastThought
        val line = when {
            snapshot.status == dev.phoneagent.agent.RunStatus.AWAITING_MODEL -> "Thinking…"
            snapshot.status == dev.phoneagent.agent.RunStatus.ACTING -> "Acting…"
            snapshot.status == dev.phoneagent.agent.RunStatus.RECOVERING ->
                snapshot.lastError?.take(100) ?: "Recovering…"
            thought != null -> thought.take(80)
            else -> "Step ${snapshot.stepCount}"
        }
        overlay?.setStatus(line)
        LiveHud.ensure(this)
        LiveHud.setAction(line)
        updateNotification(
            when (snapshot.status) {
                dev.phoneagent.agent.RunStatus.DONE -> "Done"
                dev.phoneagent.agent.RunStatus.UNVERIFIED -> "Done (unverified)"
                dev.phoneagent.agent.RunStatus.FAILED -> "Failed"
                dev.phoneagent.agent.RunStatus.AWAITING_INPUT -> "Waiting for you"
                dev.phoneagent.agent.RunStatus.STOPPED -> "Stopped by you"
                dev.phoneagent.agent.RunStatus.INTERRUPTED -> "Interrupted"
                dev.phoneagent.agent.RunStatus.TIMED_OUT -> "Timed out"
                else -> "Step ${snapshot.stepCount}: $line"
            }
        )
        persistIfChanged(snapshot)
        if (!snapshot.isActive) {
            // IDLE means no run has begun (or the state was cleared) — never the
            // moment to schedule autopilot. Everything else is a finished run.
            if (snapshot.status == dev.phoneagent.agent.RunStatus.IDLE) {
                teardownShortly()
            } else {
                onRunFinished(snapshot)
            }
        }
    }

    /**
     * Autopilot's heart: when a run ends, decide — exactly once — whether the survey
     * comes back (always-running), whether STOP paused the mode, and what the chat
     * should be told. Pure scheduling rules live in [dev.phoneagent.agent.Autopilot].
     */
    private fun onRunFinished(snapshot: RunSnapshot) {
        if (terminalHandled) return
        terminalHandled = true
        // The run really ended: the hands retract naturally, then their window detaches.
        AgentHands.onRunFinished()
        val outcome = snapshot.outcome
        if (snapshot.status == dev.phoneagent.agent.RunStatus.STOPPED ||
            outcome is dev.phoneagent.agent.RunOutcome.StoppedByUser ||
            outcome is dev.phoneagent.agent.RunOutcome.Aborted
        ) {
            // STOP (or an abort needing attention) pauses autopilot until re-engagement.
            dev.phoneagent.agent.Autopilot.suspended = true
        }
        // One line per idle survey run — the user sees what the free hand has been up to.
        if (AgentRuntime.isIdleRun) {
            appendChatNotice(dev.phoneagent.agent.Autopilot.notice(outcome, snapshot.stepCount))
        }
        val delayMs = dev.phoneagent.agent.Autopilot.relaunchDelayMs(
            outcome,
            System.currentTimeMillis() - snapshot.startedAtMillis
        )
        if (delayMs <= 0L) {
            teardownShortly()
            return
        }
        val gap = "Autopilot: next survey…"
        overlay?.setStatus(gap)
        updateNotification(gap)
        scope.launch {
            kotlinx.coroutines.delay(delayMs)
            // A user task started during the gap — it owns the service now.
            if (AgentRuntime.isRunning) return@launch
            val s = runCatching { PhoneAgentApp.instance.settings.settings.first() }.getOrNull()
            if (s?.autopilot != true || dev.phoneagent.agent.Autopilot.suspended) {
                teardownShortly()
                return@launch
            }
            startRun(
                Intent(this@AgentService, AgentService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_TASK, dev.phoneagent.agent.Autopilot.IDLE_TASK)
                    .putExtra(EXTRA_IDLE, true)
            )
        }
    }

    private fun appendChatNotice(text: String) {
        scope.launch {
            runCatching {
                PhoneAgentApp.instance.conversation.append(
                    dev.phoneagent.data.ConversationMessage(
                        id = System.currentTimeMillis(),
                        role = "assistant",
                        text = text,
                        kind = dev.phoneagent.data.ConversationRepository.KIND_NOTICE,
                    )
                )
            }
        }
    }

    private fun teardownShortly() {
        scope.launch {
            kotlinx.coroutines.delay(1200)
            // A new run may have taken over during the delay (task preemption).
            if (AgentRuntime.isRunning) return@launch
            overlay?.hide()
            AgentHands.detachNow()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhoneAgent:run").apply {
            setReferenceCounted(false)
            runCatching { acquire(MAX_RUN_MS) }
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        observeJob?.cancel()
        stopJob?.cancel()
        overlay?.hide()
        AgentHands.detachNow()
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ notifications

    private fun createChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.app_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shown while PhoneAgent is running a task."
                    setShowBadge(false)
                }
            )
            // Confirmations must interrupt: they are a safety prompt, not a status update.
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID_CONFIRM,
                    "Approval needed",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Asks you to approve a sensitive action before it happens."
                    enableVibration(true)
                }
            )
        }
    }

    private fun buildNotification(status: String, resumable: PersistedRun? = null): Notification {
        // No content intent on purpose: this notification used to open MainActivity,
        // which pulled the user (and the app being controlled) off screen mid-run.
        // Tapping the run notification now changes nothing — the run keeps working
        // from wherever the user is; STOP stays available on the notification itself.
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, AgentService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(status)
            .addAction(Notification.Action.Builder(null, "STOP", stop).build())
        if (resumable != null && RunTransitions.canResume(resumable)) {
            // D22: explicit user affordance only — Resume is never fired automatically.
            val resume = PendingIntent.getService(
                this, 2,
                Intent(this, AgentService::class.java).setAction(ACTION_RESUME),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(Notification.Action.Builder(null, "RESUME", resume).build())
        }
        return builder
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    private fun updateNotification(status: String, resumable: PersistedRun? = null) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.notify(NOTIFICATION_ID, buildNotification(status, resumable)) }
    }

    companion object {
        const val CHANNEL_ID = "phoneagent_agent"
        const val CHANNEL_ID_CONFIRM = "phoneagent_confirm"
        const val NOTIFICATION_ID = 42
        const val ACTION_START = "dev.phoneagent.action.START"
        const val ACTION_STOP = "dev.phoneagent.action.STOP"
        const val ACTION_PAUSE = "dev.phoneagent.action.PAUSE"
        const val ACTION_RESUME = "dev.phoneagent.action.RESUME"
        const val EXTRA_TASK = "dev.phoneagent.extra.TASK"
        const val EXTRA_IDLE = "dev.phoneagent.extra.IDLE"
        private const val MAX_RUN_MS = 60 * 60 * 1000L

        fun start(context: Context, task: String, idle: Boolean = false) {
            val intent = Intent(context, AgentService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_TASK, task)
                .putExtra(EXTRA_IDLE, idle)
            context.startForegroundService(intent)
        }

        /** Autopilot: start (or re-arm) the standing device survey. */
        fun startAutopilot(context: Context) =
            start(context, dev.phoneagent.agent.Autopilot.IDLE_TASK, idle = true)

        fun stop(context: Context) {
            val intent = Intent(context, AgentService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }
    }
}
