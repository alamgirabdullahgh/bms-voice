package com.alamgir.bmsclearvoice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/** Keeps a phone-to-phone call (waiting, ringing, talking) alive while the app is in the background. */
class CallService : Service() {

    companion object {
        const val A_HOST_WIFI = "com.alamgir.bmsclearvoice.HOST_WIFI"
        const val A_HOST_BT = "com.alamgir.bmsclearvoice.HOST_BT"
        const val A_CALL_WIFI = "com.alamgir.bmsclearvoice.CALL_WIFI"
        const val A_CALL_BT = "com.alamgir.bmsclearvoice.CALL_BT"
        const val A_ANSWER = "com.alamgir.bmsclearvoice.ANSWER"
        const val A_DECLINE = "com.alamgir.bmsclearvoice.DECLINE"
        const val A_HANGUP = "com.alamgir.bmsclearvoice.HANGUP"
        const val X_ADDR = "addr"
        const val X_NAME = "name"
        private const val CH = "bms_call"
        private const val CH_RING = "bms_call_ring"
        private const val NOTIF = 2
    }

    private val h = Handler(Looper.getMainLooper())
    private var ring: Ringtone? = null
    private var stopTask: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val starting = action == A_HOST_WIFI || action == A_HOST_BT || action == A_CALL_WIFI || action == A_CALL_BT
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH, "BMS call", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_RING, "BMS incoming call", NotificationManager.IMPORTANCE_HIGH))
        stopTask?.let { h.removeCallbacks(it) }
        stopTask = null
        if (starting) {
            val n = buildNotif()
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTIF, n)
        }
        CallSession.onChange = { h.post { onState() } }
        val ctx = applicationContext
        when (action) {
            A_HOST_WIFI -> CallSession.hostWifi(ctx)
            A_HOST_BT -> CallSession.hostBt(ctx)
            A_CALL_WIFI -> CallSession.callWifi(ctx, intent?.getStringExtra(X_ADDR) ?: "")
            A_CALL_BT -> CallSession.callBt(ctx, intent?.getStringExtra(X_ADDR) ?: "", intent?.getStringExtra(X_NAME) ?: "")
            A_ANSWER -> CallSession.answer()
            A_DECLINE -> CallSession.decline()
            A_HANGUP -> CallSession.hangup()
        }
        return START_NOT_STICKY
    }

    private fun onState() {
        val s = CallSession.state
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF, buildNotif())
        if (s == CallState.INCOMING) startRing() else stopRing()
        stopTask?.let { h.removeCallbacks(it) }
        stopTask = null
        if (s == CallState.ENDED || s == CallState.IDLE) {
            val t = Runnable { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            stopTask = t
            h.postDelayed(t, 2500)
        }
    }

    private fun act(code: Int, action: String): PendingIntent =
        PendingIntent.getService(this, code, Intent(this, CallService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    @Suppress("DEPRECATION")
    private fun buildNotif(): Notification {
        val s = CallSession.state
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, CallActivity::class.java).putExtra("link", if (CallSession.link == CallLink.BLUETOOTH) "bt" else "wifi"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val ringing = s == CallState.INCOMING
        val title = when (s) {
            CallState.WAITING -> "Waiting for a call"
            CallState.CALLING -> "Calling…"
            CallState.INCOMING -> "Incoming call"
            CallState.CONNECTED -> "In a call"
            CallState.ENDED -> "Call ended"
            CallState.IDLE -> "BMS call"
        }
        val b = Notification.Builder(this, if (ringing) CH_RING else CH)
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentTitle(title)
            .setContentText(if (CallSession.peerName.isNotBlank()) CallSession.peerName else CallSession.info)
            .setContentIntent(open)
            .setOngoing(true)
        if (ringing) {
            b.addAction(android.R.drawable.ic_menu_call, "Answer", act(1, A_ANSWER))
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Decline", act(2, A_DECLINE))
        } else if (s != CallState.ENDED && s != CallState.IDLE) {
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel, if (s == CallState.CONNECTED) "Hang up" else "Cancel", act(3, A_HANGUP))
        }
        return b.build()
    }

    private fun startRing() {
        if (ring?.isPlaying == true) return
        try {
            val r = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
            if (Build.VERSION.SDK_INT >= 28) r?.isLooping = true
            r?.play()
            ring = r
        } catch (_: Exception) {}
    }

    private fun stopRing() {
        try { ring?.stop() } catch (_: Exception) {}
        ring = null
    }

    override fun onDestroy() {
        CallSession.onChange = null
        CallSession.shutdown()
        stopRing()
        super.onDestroy()
    }
}
