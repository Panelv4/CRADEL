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
        // P1: the response must name the request it answers; a missing id can
        // never complete a prompt (broker ignores mismatches → timeout → deny).
        val id = intent.getLongExtra(EXTRA_ID, NO_ID)
        context?.let { ApprovalBroker.respondFromNotification(it, approve, id) }
    }

    companion object {
        const val ACTION_APPROVE = "dev.phoneagent.action.APPROVE"
        const val ACTION_DENY = "dev.phoneagent.action.DENY"
        const val EXTRA_ID = "dev.phoneagent.extra.APPROVAL_ID"
        const val NO_ID = -1L
    }
}
