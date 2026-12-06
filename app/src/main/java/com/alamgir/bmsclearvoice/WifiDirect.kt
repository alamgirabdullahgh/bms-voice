package com.alamgir.bmsclearvoice

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * The phone's own Wi-Fi Direct (the same system file-transfer apps use): finds nearby phones,
 * connects phone-to-phone without a router. A service keeps this phone visible; the call screen lists the others.
 */
@SuppressLint("MissingPermission")
class WifiDirect(
    private val ctx: Context,
    private val onPeers: ((List<WifiP2pDevice>) -> Unit)?,
    private val onGroup: ((WifiP2pInfo) -> Unit)?
) {
    private val mgr = ctx.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var ch: WifiP2pManager.Channel? = null
    private var registered = false
    private var active = false
    private var period = 45000L
    private val h = Handler(Looper.getMainLooper())

    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val m = mgr ?: return
            val chan = ch ?: return
            when (i.action) {
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> try {
                    m.requestPeers(chan) { list -> onPeers?.invoke(list.deviceList.toList()) }
                } catch (_: Exception) {}
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> try {
                    m.requestConnectionInfo(chan) { info -> if (info != null && info.groupFormed) onGroup?.invoke(info) }
                } catch (_: Exception) {}
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            discover()
            h.postDelayed(this, period)
        }
    }

    fun start(periodMs: Long) {
        val m = mgr ?: return
        if (active) return
        period = periodMs
        try { ch = m.initialize(ctx, Looper.getMainLooper(), null) } catch (_: Exception) { return }
        val f = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(rx, f, Context.RECEIVER_NOT_EXPORTED) else ctx.registerReceiver(rx, f)
            registered = true
        } catch (_: Exception) {}
        active = true
        h.post(tick)
    }

    fun stop() {
        active = false
        h.removeCallbacks(tick)
        if (registered) { try { ctx.unregisterReceiver(rx) } catch (_: Exception) {}; registered = false }
        try { mgr?.stopPeerDiscovery(ch, null) } catch (_: Exception) {}
        try { if (Build.VERSION.SDK_INT >= 27) ch?.close() } catch (_: Exception) {}
        ch = null
    }

    fun discover() {
        try {
            mgr?.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {}
                override fun onFailure(reason: Int) {}
            })
        } catch (_: Exception) {}
    }

    /** Connects to the chosen phone (the other phone shows the system's "accept" box once). */
    fun connect(address: String, done: (Boolean) -> Unit) {
        val m = mgr
        val c = ch
        if (m == null || c == null) { done(false); return }
        val cfg = WifiP2pConfig()
        cfg.deviceAddress = address
        cfg.wps.setup = WpsInfo.PBC
        cfg.groupOwnerIntent = 0
        fun go() {
            h.postDelayed({
                try {
                    m.connect(c, cfg, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() { done(true) }
                        override fun onFailure(reason: Int) { done(false) }
                    })
                } catch (_: Exception) { done(false) }
            }, 400)
        }
        try {
            m.removeGroup(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { go() }
                override fun onFailure(reason: Int) { go() }
            })
        } catch (_: Exception) { go() }
    }
}
