package dev.phoneagent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import dev.phoneagent.ui.voice.OrbVoiceActivity
import dev.phoneagent.R

/**
 * User-enabled persistent orb. The microphone is NOT kept open: tapping the visible orb
 * opens CRADEL's voice-input flow, which uses the phone's speech recognizer.
 */
class FloatingOrbService : Service() {
    private var controller: FloatingOrbController? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        // Never MainActivity: talking must not pull the user out of their current app.
        val talkIntent = Intent(this, OrbVoiceActivity::class.java)
            .setAction(ACTION_TALK)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val talkPendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_TALK,
            talkIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        controller = FloatingOrbController(this) {
            setOrbListening(true)
            runCatching { talkPendingIntent.send() }
                .onFailure { setOrbListening(false) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISABLE -> {
                setEnabled(this, false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_VOICE_IDLE -> {
                controller?.setListening(false)
                return START_STICKY
            }
            ACTION_VOICE_ACTIVE -> {
                controller?.setListening(true)
                return START_STICKY
            }
            else -> {
                if (!isEnabled(this) || !Settings.canDrawOverlays(this)) {
                    setEnabled(this, false)
                    stopSelf()
                    return START_NOT_STICKY
                }
                startAsForeground()
                controller?.show()
                return START_STICKY
            }
        }
    }

    private fun startAsForeground() {
        val open = PendingIntent.getActivity(
            this,
            REQUEST_TALK,
            Intent(this, OrbVoiceActivity::class.java).setAction(ACTION_TALK)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val disable = PendingIntent.getService(
            this,
            REQUEST_DISABLE,
            Intent(this, FloatingOrbService::class.java).setAction(ACTION_DISABLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("CRADEL floating orb is on")
            .setContentText("Tap the orb, then say CRADEL … Microphone is off until you tap.")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "TURN OFF", disable).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "CRADEL floating orb", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Persistent notification while the user-enabled CRADEL orb is floating."
                    setShowBadge(false)
                }
            )
        }
    }

    private fun setOrbListening(active: Boolean) {
        controller?.setListening(active)
    }

    override fun onDestroy() {
        controller?.hide()
        controller = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_TALK = "dev.phoneagent.action.ORB_TALK"
        private const val ACTION_DISABLE = "dev.phoneagent.action.ORB_DISABLE"
        private const val ACTION_VOICE_ACTIVE = "dev.phoneagent.action.ORB_VOICE_ACTIVE"
        private const val ACTION_VOICE_IDLE = "dev.phoneagent.action.ORB_VOICE_IDLE"
        private const val CHANNEL_ID = "phoneagent_floating_orb"
        private const val NOTIFICATION_ID = 47
        private const val REQUEST_TALK = 4701
        private const val REQUEST_DISABLE = 4702
        private const val PREFS = "phoneagent_floating_orb"
        private const val KEY_ENABLED = "enabled"

        fun isEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

        fun enable(context: Context): Boolean {
            if (!Settings.canDrawOverlays(context)) return false
            setEnabled(context, true)
            val intent = Intent(context, FloatingOrbService::class.java)
            runCatching { context.startForegroundService(intent) }.onFailure {
                setEnabled(context, false)
                return false
            }
            return true
        }

        fun disable(context: Context) {
            setEnabled(context, false)
            val intent = Intent(context, FloatingOrbService::class.java).setAction(ACTION_DISABLE)
            runCatching { context.startService(intent) }
        }

        /** Signal the active service without ever requesting microphone access itself. */
        fun markVoiceActive(context: Context, active: Boolean) {
            if (!isEnabled(context)) return
            val intent = Intent(context, FloatingOrbService::class.java)
                .setAction(if (active) ACTION_VOICE_ACTIVE else ACTION_VOICE_IDLE)
            runCatching { context.startService(intent) }
        }

        /** Latest recognizer RMS for overlay waves. 0 when idle. */
        @Volatile
        var voiceRms: Float = 0f
            private set

        fun setVoiceRms(value: Float) {
            voiceRms = value.coerceAtLeast(0f)
        }

        private fun setEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        }
    }
}
