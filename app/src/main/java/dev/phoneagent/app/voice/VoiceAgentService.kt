package dev.phoneagent.app.voice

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.phoneagent.app.MainActivity
import dev.phoneagent.app.PhoneAgentApplication

class VoiceAgentService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as PhoneAgentApplication).container
        when (intent?.action) {
            ACTION_STOP -> {
                container.voiceController.stopSession()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MUTE -> {
                container.voiceController.toggleMute()
            }
        }

        val muted = container.voiceController.state.value.muted
        val notification = buildNotification(muted)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "PhoneAgent Live Voice",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Active Gemini Live voice agent session"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(muted: Boolean): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val muteIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, VoiceAgentService::class.java).setAction(ACTION_TOGGLE_MUTE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, VoiceAgentService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val statusText = if (muted) {
            "Mic muted — tap Mute to resume"
        } else {
            "Listening with Gemini 3.8 Live"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("PhoneAgent Voice Active")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(
                0,
                if (muted) "Unmute" else "Mute",
                muteIntent,
            )
            .addAction(
                0,
                "Stop",
                stopIntent,
            )
            .build()
    }

    companion object {
        const val ACTION_START = "dev.phoneagent.app.voice.START"
        const val ACTION_STOP = "dev.phoneagent.app.voice.STOP"
        const val ACTION_TOGGLE_MUTE = "dev.phoneagent.app.voice.TOGGLE_MUTE"
        const val ACTION_REFRESH_NOTIFICATION = "dev.phoneagent.app.voice.REFRESH"
        private const val CHANNEL_ID = "phoneagent_voice"
        private const val NOTIFICATION_ID = 4201
    }
}
