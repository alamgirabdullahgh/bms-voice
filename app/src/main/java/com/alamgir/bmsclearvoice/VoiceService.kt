package com.alamgir.bmsclearvoice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

class VoiceService : Service() {

    companion object {
        @Volatile var engine: AudioEngine? = null
        @Volatile var lastError: String? = null
        const val EXTRA_MODE = "mode"
        const val EXTRA_OUTPUT_ID = "output_id"
        private const val CHANNEL = "bms_clearvoice"
        private const val NOTIF_ID = 1
        fun isRunning() = engine?.running == true
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val mode = OutputMode.valueOf(intent?.getStringExtra(EXTRA_MODE) ?: OutputMode.PHONE_SPEAKER.name)
        val outId = intent?.getIntExtra(EXTRA_OUTPUT_ID, -1) ?: -1
        lastError = null

        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "BMS", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notif = Notification.Builder(this, CHANNEL)
            .setContentTitle("BMS is live")
            .setContentText("Your voice is going to the speaker")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(NOTIF_ID, notif)

        val call = CallSession.state
        if (call == CallState.CALLING || call == CallState.INCOMING || call == CallState.CONNECTED) {
            lastError = "কল চলার সময় এটা চালু হয় না"
            stopSelf()
            return START_NOT_STICKY
        }
        engine?.stop()
        val e = AudioEngine(this)
        engine = e
        e.start(mode, outId) { msg ->
            lastError = msg
            Handler(Looper.getMainLooper()).post { stopSelf() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        engine?.stop()
        engine = null
        super.onDestroy()
    }
}
