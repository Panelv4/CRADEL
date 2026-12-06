package dev.phoneagent.ui.stop

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.phoneagent.R
import dev.phoneagent.policy.ApprovalHandler
import dev.phoneagent.policy.RiskClass
import dev.phoneagent.service.AgentService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Carries an approval request from the agent loop (background) to the human (foreground).
 *
 * Two surfaces:
 *  1. A full-screen dialog in the app, driven by [pending] — used when PhoneAgent is visible.
 *  2. A heads-up notification with Approve/Deny — used when the user has navigated away, which
 *     is the normal case because the agent is driving other apps.
 *
 * Default is DENY: if nothing answers (timeout, process death, notification dismissed), the
 * action does not happen. Nothing here can auto-approve.
 */
object ApprovalBroker : ApprovalHandler {

    data class Pending(
        val id: Long,
        val risk: RiskClass,
        val reason: String,
        val detail: String
    )

    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending.asStateFlow()

    private var current: CompletableDeferred<Boolean>? = null
    private var nextId = 1L

    override suspend fun request(risk: RiskClass, reason: String, detail: String): Boolean {
        val request = Pending(nextId++, risk, reason, detail)
        val deferred = CompletableDeferred<Boolean>()
        current = deferred
        _pending.value = request

        notifyHeadsUp(request)

        // Hard timeout: an unanswered prompt is a "no". 120 s is long enough for a human to
        // read the notification and short enough that the phone is not held hostage.
        val result = kotlinx.coroutines.withTimeoutOrNull(APPROVAL_TIMEOUT_MS) {
            deferred.await()
        } ?: false

        if (_pending.value?.id == request.id) _pending.value = null
        current = null
        return result
    }

    /**
     * P1 (PART 4): responses are bound to a request id. A stale tap (old
     * notification, dismissed dialog racing a new prompt) can only answer ITS
     * request — never a newer one. Unknown/mismatched ids are ignored, so the
     * real prompt keeps waiting and times out to the default deny.
     */
    fun respond(id: Long, approve: Boolean) {
        val pendingNow = _pending.value ?: return
        if (pendingNow.id != id) return
        current?.complete(approve)
        _pending.value = null
        current = null
    }

    /** Called by the notification action (via a broadcast/service intent). */
    fun respondFromNotification(context: Context, approve: Boolean, id: Long) {
        respond(id, approve)
        val manager = context.getSystemService(NotificationManager::class.java)
        runCatching { manager?.cancel(CONFIRM_NOTIFICATION_ID) }
    }

    fun cancelAll() {
        current?.complete(false)
        current = null
        _pending.value = null
        // P5: a stopped/dead run must not leave the ongoing heads-up prompt on
        // screen — no live request can ever answer it any more (it is not
        // swipe-dismissable while ongoing, so dismissing is mandatory here).
        AppContextHolder.context?.let { ctx ->
            val manager = ctx.getSystemService(NotificationManager::class.java)
            runCatching { manager?.cancel(CONFIRM_NOTIFICATION_ID) }
        }
    }

    private fun notifyHeadsUp(request: Pending) {
        val context = AppContextHolder.context ?: return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val approveIntent = PendingIntent.getBroadcast(
            context,
            100,
            Intent(context, ApprovalReceiver::class.java)
                .setAction(ApprovalReceiver.ACTION_APPROVE)
                .putExtra(ApprovalReceiver.EXTRA_ID, request.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val denyIntent = PendingIntent.getBroadcast(
            context,
            101,
            Intent(context, ApprovalReceiver::class.java)
                .setAction(ApprovalReceiver.ACTION_DENY)
                .putExtra(ApprovalReceiver.EXTRA_ID, request.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = Notification.Builder(context, AgentService.CHANNEL_ID_CONFIRM)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Approve ${request.risk.label}?")
            .setContentText(request.detail)
            .setStyle(Notification.BigTextStyle().bigText("${request.reason}\n\nAction: ${request.detail}"))
            .setPriority(Notification.PRIORITY_HIGH)
            .setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(false)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Deny", denyIntent).build())
            .addAction(Notification.Action.Builder(null, "Approve", approveIntent).build())
            .build()

        runCatching { manager.notify(CONFIRM_NOTIFICATION_ID, notification) }
    }

    const val CONFIRM_NOTIFICATION_ID = 43
    private const val APPROVAL_TIMEOUT_MS = 120_000L
}

/** Holds the application context so the broker can post notifications without plumbing. */
object AppContextHolder {
    @Volatile
    var context: Context? = null
}
