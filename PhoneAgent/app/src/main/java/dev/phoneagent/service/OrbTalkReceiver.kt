package dev.phoneagent.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The orb notification's tap target. Listens in place via [OrbVoiceEngine] —
 * deliberately NOT an activity, so tapping the notification can never bring
 * CRADEL's main screen (or any CRADEL screen) over the app the user is in.
 */
class OrbTalkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == FloatingOrbService.ACTION_TALK) {
            OrbVoiceEngine.talk(context)
        }
    }
}
