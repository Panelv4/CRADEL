package dev.phoneagent.ui.stop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles Approve/Deny from the heads-up notification.
 *
 * Deliberately a receiver and not an activity: tapping "Approve" must not steal focus from the
 * app the agent is driving, which would change the screen and invalidate the pending action.
 */
class ApprovalReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val approve = when (intent?.action) {
            ACTION_APPROVE -> true
            ACTION_DENY -> false
            else -> return
        }
        context?.let { ApprovalBroker.respondFromNotification(it, approve) }
    }

    companion object {
        const val ACTION_APPROVE = "dev.phoneagent.action.APPROVE"
        const val ACTION_DENY = "dev.phoneagent.action.DENY"
        const val EXTRA_ID = "dev.phoneagent.extra.APPROVAL_ID"
    }
}
