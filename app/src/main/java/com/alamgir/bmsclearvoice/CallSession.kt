package com.alamgir.bmsclearvoice

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID

enum class CallState { IDLE, WAITING, CALLING, INCOMING, CONNECTED, ENDED }
enum class CallLink { BLUETOOTH, WIFI }

/** The one current call: who is calling whom, the link, the audio engine. Screens read it; CallService keeps it alive. */
object CallSession {
    private val BT_UUID: UUID = UUID.fromString("7a1e5d3c-2b4f-4c6a-9d8e-0b1c2d3e4f50")

    @Volatile var state = CallState.IDLE
    @Volatile var info = ""
    @Volatile var peerName = ""
    @Volatile var link = CallLink.WIFI
    @Volatile var muted = false
    @Volatile var speaker = false
    @Volatile var connectedAt = 0L
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile var engine: CallEngine? = null

    private var transport: CallTransport? = null
    private var listener: BluetoothServerSocket? = null
    private var responder: WifiDiscovery.Responder? = null
    private var app: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private var timeout: Runnable? = null

    private fun set(s: CallState, i: String, who: String = peerName) {
        state = s; info = i; peerName = who
        onChange?.invoke()
    }

    private val events = object : TransportEvents {
        override fun onIncoming(who: String) {
            synchronized(CallSession) { if (state == CallState.WAITING) set(CallState.INCOMING, "Incoming call", who) }
        }
        override fun onAccepted() { startTalking() }
        override fun onHangup(reason: String) { endCall(reason) }
    }

    private fun teardown() {
        cancelTimeout()
        val e = engine; engine = null
        val t = transport; transport = null
        val l = listener; listener = null
        val r = responder; responder = null
        try { e?.stop() } catch (_: Exception) {}
        try { t?.close() } catch (_: Exception) {}
        try { l?.close() } catch (_: Exception) {}
        try { r?.stop() } catch (_: Exception) {}
    }

    private fun begin(l: CallLink, s: CallState, i: String, who: String) {
        synchronized(this) {
            teardown()
            link = l; muted = false; speaker = false
            set(s, i, who)
        }
    }

    private fun scheduleTimeout() {
        cancelTimeout()
        val r = Runnable { if (state == CallState.CALLING) hangupWith("No answer") }
        timeout = r
        main.postDelayed(r, 45000)
    }

    private fun cancelTimeout() {
        timeout?.let { main.removeCallbacks(it) }
        timeout = null
    }

    // ───── waiting for a call ─────
    fun hostWifi(ctx: Context) {
        app = ctx.applicationContext
        begin(CallLink.WIFI, CallState.WAITING, "Waiting for a call", "")
        try {
            val t = UdpTransport(events, true, null)
            synchronized(this) { transport = t }
            t.start()
            val r = WifiDiscovery.Responder()
            synchronized(this) { responder = r }
            r.start()
        } catch (e: Exception) {
            endCall("Wi-Fi error: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun hostBt(ctx: Context) {
        app = ctx.applicationContext
        val ad = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (ad == null || !ad.isEnabled) {
            begin(CallLink.BLUETOOTH, CallState.WAITING, "", "")
            endCall("Turn Bluetooth on first")
            return
        }
        begin(CallLink.BLUETOOTH, CallState.WAITING, "Waiting for a call", "")
        Thread({
            try {
                val ss = ad.listenUsingRfcommWithServiceRecord("BMS Call", BT_UUID)
                synchronized(this) { listener = ss }
                val s = ss.accept()
                try { ss.close() } catch (_: Exception) {}
                val t = BtTransport(events, s, true)
                synchronized(this) { transport = t }
                t.start()
            } catch (e: Exception) {
                if (state == CallState.WAITING) endCall("Bluetooth error: ${e.message}")
            }
        }, "bt-listen").start()
    }

    // ───── calling someone ─────
    fun callWifi(ctx: Context, ip: String) {
        app = ctx.applicationContext
        val addr = try { InetAddress.getByName(ip.trim()) } catch (_: Exception) { null }
        if (addr == null || ip.isBlank()) {
            begin(CallLink.WIFI, CallState.CALLING, "", ip)
            endCall("Invalid address")
            return
        }
        begin(CallLink.WIFI, CallState.CALLING, "Calling…", ip.trim())
        val t = UdpTransport(events, false, InetSocketAddress(addr, WifiDiscovery.PORT))
        synchronized(this) { transport = t }
        t.start()
        scheduleTimeout()
    }

    @SuppressLint("MissingPermission")
    fun callBt(ctx: Context, address: String, name: String) {
        app = ctx.applicationContext
        val ad = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (ad == null || !ad.isEnabled) {
            begin(CallLink.BLUETOOTH, CallState.CALLING, "", name)
            endCall("Turn Bluetooth on first")
            return
        }
        begin(CallLink.BLUETOOTH, CallState.CALLING, "Calling…", name)
        Thread({
            try {
                ad.cancelDiscovery()
                val dev = ad.getRemoteDevice(address)
                val s = dev.createRfcommSocketToServiceRecord(BT_UUID)
                s.connect()
                var stale = false
                synchronized(this) {
                    if (state != CallState.CALLING) stale = true
                    else { val t = BtTransport(events, s, false); transport = t; t.start() }
                }
                if (stale) { try { s.close() } catch (_: Exception) {} } else scheduleTimeout()
            } catch (e: Exception) {
                endCall("Could not connect. On the other phone open BMS > Bluetooth Call > Wait for a call.")
            }
        }, "bt-call").start()
    }

    // ───── answering / ending ─────
    fun answer() {
        val t = transport ?: return
        if (state != CallState.INCOMING) return
        Thread({
            try { t.answer() } catch (_: Exception) {}
            startTalking()
        }, "call-answer").start()
    }

    fun decline() = hangupWith("Call declined")
    fun hangup() = hangupWith("Call ended")

    private fun hangupWith(reason: String) {
        val t = transport
        Thread({
            try { t?.sendControl(CallTransport.T_HANGUP) } catch (_: Exception) {}
            endCall(reason)
        }, "call-hangup").start()
    }

    private fun startTalking() {
        synchronized(this) {
            if (state != CallState.CALLING && state != CallState.INCOMING) return
            val t = transport ?: return
            val ctx = app ?: return
            cancelTimeout()
            try { if (VoiceService.isRunning()) ctx.stopService(Intent(ctx, VoiceService::class.java)) } catch (_: Exception) {}
            val e = CallEngine(ctx, t)
            engine = e
            connectedAt = System.currentTimeMillis()
            set(CallState.CONNECTED, "Connected", peerName)
            e.start { reason -> endCall(reason) }
        }
    }

    fun endCall(reason: String) {
        synchronized(this) {
            if (state == CallState.IDLE || state == CallState.ENDED) return
            teardown()
            set(CallState.ENDED, reason, peerName)
        }
    }

    fun shutdown() = endCall("Stopped")

    fun changeMuted(v: Boolean) { muted = v; engine?.muted = v; onChange?.invoke() }
    fun changeSpeaker(v: Boolean) { speaker = v; engine?.setSpeaker(v); onChange?.invoke() }
}
