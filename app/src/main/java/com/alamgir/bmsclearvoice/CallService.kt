package com.alamgir.bmsclearvoice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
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
        const val A_ARM_WIFI = "com.alamgir.bmsclearvoice.ARM_WIFI"
        const val A_ARM_BT = "com.alamgir.bmsclearvoice.ARM_BT"
        const val A_READY = "com.alamgir.bmsclearvoice.READY"
        const val A_READY_OFF = "com.alamgir.bmsclearvoice.READY_OFF"
        const val X_ADDR = "addr"
        const val X_NAME = "name"
        private const val CH = "bms_call"
        private const val CH_RING = "bms_call_ring"
        private const val CH_OUT = "bms_call_out"
        private const val NOTIF = 2

        fun isReady(c: Context): Boolean = true
        fun setReady(c: Context, v: Boolean) { c.getSharedPreferences("bms_call", Context.MODE_PRIVATE).edit().putBoolean("wifi_ready", v).apply() }

        /** Always-ready mode: phone listens for Wi-Fi calls in the background, no "Wait for a call" needed. */
        fun startReady(c: Context) {
            try { c.startForegroundService(Intent(c, CallService::class.java).setAction(A_READY)) } catch (_: Exception) {}
        }
    }

    private val h = Handler(Looper.getMainLooper())
    private var ring: Ringtone? = null
    private var stopTask: Runnable? = null
    private var p2p: WifiDirect? = null
    // Bluetooth may be switched on later: keep trying to listen while ready and waiting
    private val btCheck = object : Runnable {
        override fun run() {
            if (isReady(applicationContext)) {
                Messages.listen(applicationContext)
                if (CallSession.state == CallState.WAITING) CallSession.startBtListener(applicationContext)
                h.postDelayed(this, 20000)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val starting = action == A_HOST_WIFI || action == A_HOST_BT || action == A_CALL_WIFI || action == A_CALL_BT || action == A_READY || action == A_ARM_WIFI || action == A_ARM_BT
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH, "BMS call", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_RING, "BMS incoming call", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_OUT, "BMS outgoing call", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null); enableVibration(false) })
        stopTask?.let { h.removeCallbacks(it) }
        stopTask = null
        if (starting) {
            val n = buildNotif()
            try {
                if (action == A_READY && Build.VERSION.SDK_INT >= 34) startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                else if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                else startForeground(NOTIF, n)
            } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        }
        CallSession.onChange = { h.post { onState() } }
        val ctx = applicationContext
        when (action) {
            A_READY -> readyStart(ctx)
            A_ARM_WIFI -> { readyStart(ctx); armWifi(ctx) }
            A_ARM_BT -> { readyStart(ctx); armBt() }
            A_READY_OFF -> {
                setReady(ctx, false)
                if (CallSession.state == CallState.WAITING && CallSession.link == CallLink.WIFI) CallSession.endCall("Stopped")
                else if (CallSession.state == CallState.IDLE || CallSession.state == CallState.ENDED) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            }
            A_HOST_WIFI -> CallSession.hostWifi(ctx)
            A_HOST_BT -> CallSession.hostBt(ctx)
            A_CALL_WIFI -> CallSession.callWifi(ctx, intent?.getStringExtra(X_ADDR) ?: "")
            A_CALL_BT -> CallSession.callBt(ctx, intent?.getStringExtra(X_ADDR) ?: "", intent?.getStringExtra(X_NAME) ?: "")
            A_ANSWER -> {
                // always-ready mode started with a non-microphone type: switch to microphone now that the person acted
                if (Build.VERSION.SDK_INT >= 29) try { startForeground(NOTIF, buildNotif(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) } catch (_: Exception) {}
                CallSession.answer()
            }
            A_DECLINE -> CallSession.decline()
            A_HANGUP -> CallSession.hangup()
        }
        return START_NOT_STICKY
    }

    private fun readyStart(ctx: Context) {
        if (p2p == null) { val w = WifiDirect(ctx, null, null); p2p = w; w.start(45000) }
        if (CallSession.state == CallState.IDLE || CallSession.state == CallState.ENDED) CallSession.hostReady(ctx)
        h.removeCallbacks(btCheck); h.postDelayed(btCheck, 20000)
        Messages.listen(ctx)
    }

    // ───── "pick a phone in the phone's own Bluetooth / Wi-Fi page" -> the call starts ─────
    @Volatile private var armGen = 0
    private var armRx: BroadcastReceiver? = null
    private val armStop = Runnable { disarm() }

    private fun disarm() {
        armGen++
        h.removeCallbacks(armStop)
        armRx?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        armRx = null
    }

    @Suppress("DEPRECATION")
    private fun armBt() {
        disarm()
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                val ok = i.action == BluetoothDevice.ACTION_ACL_CONNECTED ||
                    (i.action == BluetoothDevice.ACTION_BOND_STATE_CHANGED && i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1) == BluetoothDevice.BOND_BONDED)
                if (!ok || CallSession.state != CallState.WAITING) return
                disarm()
                val n = try { d.name ?: d.address } catch (_: Exception) { d.address }
                CallSession.callBt(applicationContext, d.address, n)
            }
        }
        val f = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        try { registerReceiver(rx, f); armRx = rx } catch (_: Exception) { return }
        h.postDelayed(armStop, 180000)
    }

    private fun armWifi(ctx: Context) {
        disarm()
        val gen = armGen
        val end = System.currentTimeMillis() + 180000
        Thread({
            while (armGen == gen && System.currentTimeMillis() < end && CallSession.state == CallState.WAITING) {
                val r = WifiDiscovery.find()
                if (r.isNotEmpty() && armGen == gen) {
                    h.post { if (armGen == gen && CallSession.state == CallState.WAITING) { armGen++; CallSession.callWifi(ctx, r[0].first) } }
                    return@Thread
                }
                try { Thread.sleep(1500) } catch (_: Exception) {}
            }
        }, "wifi-arm").also { it.isDaemon = true }.start()
    }

    private fun onState() {
        val s = CallSession.state
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF, buildNotif())
        if (s == CallState.INCOMING) startRing() else stopRing()
        if (s == CallState.CALLING || s == CallState.INCOMING) {
            try { startActivity(Intent(this, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("link", if (CallSession.link == CallLink.BLUETOOTH) "bt" else "wifi")) } catch (_: Exception) {}
        }
        stopTask?.let { h.removeCallbacks(it) }
        stopTask = null
        if (s == CallState.ENDED || s == CallState.IDLE) {
            val t = Runnable {
                if (isReady(applicationContext)) {
                    // back to waiting automatically, like a phone returning to standby
                    CallSession.hostReady(applicationContext)
                } else { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            }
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
            CallState.WAITING -> if (isReady(this)) "Ready for calls" else "Waiting for a call"
            CallState.CALLING -> "Calling…"
            CallState.INCOMING -> "Incoming call"
            CallState.CONNECTED -> "In a call"
            CallState.ENDED -> "Call ended"
            CallState.IDLE -> "BMS call"
        }
        val b = Notification.Builder(this, if (ringing) CH_RING else if (s == CallState.CALLING) CH_OUT else CH)
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentTitle(title)
            .setContentText(if (CallSession.peerName.isNotBlank()) CallSession.peerName else CallSession.info)
            .setContentIntent(open)
            .setOngoing(true)
        if (s == CallState.CALLING) { b.setCategory(Notification.CATEGORY_CALL); b.setFullScreenIntent(open, true) }
        if (ringing) {
            b.setCategory(Notification.CATEGORY_CALL)
            b.setFullScreenIntent(open, true)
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
        disarm()
        h.removeCallbacks(btCheck)
        try { p2p?.stop() } catch (_: Exception) {}
        CallSession.onChange = null
        CallSession.shutdown()
        stopRing()
        super.onDestroy()
    }
}
