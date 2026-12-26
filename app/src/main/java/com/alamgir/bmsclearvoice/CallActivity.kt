package com.alamgir.bmsclearvoice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.text.InputFilter
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Talk to another phone like a SIM call: over Bluetooth (paired phones) or over Wi-Fi (same network / hotspot). */
class CallActivity : Activity() {
    private lateinit var link: CallLink
    private lateinit var content: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var renderedKey = ""
    private var timerView: TextView? = null
    private var levelBar: ProgressBar? = null
    private var pending: (() -> Unit)? = null
    private var found: List<Pair<String, String>> = emptyList()
    private var finding = false
    private val btFound = LinkedHashMap<String, String>()
    private var btRx: BroadcastReceiver? = null
    private var btScanning = false
    private var p2pPeers: List<WifiP2pDevice> = emptyList()
    private var direct: WifiDirect? = null
    private var dialing: String? = null
    private var camera: CallCamera? = null
    private var front = true
    private var remoteView: ImageView? = null
    private var chatView: TextView? = null
    private var shownVideo: ByteArray? = null
    private var shownMessages = -1
    private val draft by lazy {
        EditText(this).apply {
            hint = "Write a message"; setTextColor(Color.WHITE); setHintTextColor(grey)
            filters = arrayOf<InputFilter>(InputFilter.LengthFilter(1000))
        }
    }

    private val ticker = object : Runnable {
        override fun run() { tick(); handler.postDelayed(this, 250) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val grey = Color.parseColor("#8A99A8")

    private fun label(s: String, sp: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = sp; setTextColor(color)
        if (bold) setTypeface(null, Typeface.BOLD)
    }

    private fun button(s: String, color: String, onClick: () -> Unit) = Button(this).apply {
        text = s; textSize = 16f; setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor(color))
        setOnClickListener { onClick() }
    }

    private fun add(v: View, h: Int = -2, top: Int = 10) {
        content.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            if (h > 0) dp(h) else LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        link = if (intent.getStringExtra("link") == "bt") CallLink.BLUETOOTH else CallLink.WIFI
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(36), dp(22), dp(24))
            setBackgroundColor(Color.parseColor("#101418"))
        }
        root.addView(label(if (link == CallLink.BLUETOOTH) "Bluetooth Call" else "Wi-Fi Call", 26f, bold = true))
        root.addView(label(if (link == CallLink.BLUETOOTH) "Talk to a paired phone, both ways at once"
            else "Talk over the same Wi-Fi or hotspot, both ways at once", 13f, grey))
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(content)
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.parseColor("#101418")); addView(root) })
        withPerms(link == CallLink.BLUETOOTH) { begin() }
    }

    /** This phone always listens for calls; opening the screen just starts looking for nearby phones. */
    private fun begin() {
        CallService.startReady(this)
        startScan()
        renderedKey = ""
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
        if (need(link == CallLink.BLUETOOTH).isEmpty()) startScan()
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        stopScan()
        stopCamera()
        super.onPause()
    }

    // ───── looking for nearby phones (the phone's own Bluetooth / Wi-Fi Direct scan) ─────
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun startScan() {
        if (CallSession.state != CallState.WAITING && CallSession.state != CallState.IDLE && CallSession.state != CallState.ENDED) return
        if (link == CallLink.BLUETOOTH) {
            val ad = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return
            if (!ad.isEnabled || btRx != null) return
            try { for (d in ad.bondedDevices) btFound[d.address] = d.name ?: d.address } catch (_: Exception) {}
            val rx = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    if (i.action == BluetoothDevice.ACTION_FOUND) {
                        val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                        val n = i.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: try { d.name } catch (_: Exception) { null }
                        if (n != null || !btFound.containsKey(d.address)) btFound[d.address] = n ?: d.address
                    } else if (i.action == BluetoothAdapter.ACTION_DISCOVERY_FINISHED) btScanning = false
                    renderedKey = ""
                }
            }
            val f = IntentFilter().apply { addAction(BluetoothDevice.ACTION_FOUND); addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED) }
            try { registerReceiver(rx, f); btRx = rx } catch (_: Exception) { return }
            try { btScanning = ad.startDiscovery() } catch (_: Exception) {}
        } else {
            if (direct == null) {
                val w = WifiDirect(this, { l -> handler.post { p2pPeers = l; renderedKey = "" } }, { info -> handler.post { onGroup(info) } })
                direct = w
                w.start(30000)
            }
            if (!finding) {
                finding = true
                Thread {
                    val r = WifiDiscovery.find()
                    handler.post { found = r; finding = false; renderedKey = "" }
                }.start()
            }
        }
        renderedKey = ""
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        btRx?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        btRx = null
        if (btScanning) { try { (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.cancelDiscovery() } catch (_: Exception) {} }
        btScanning = false
        try { direct?.stop() } catch (_: Exception) {}
        direct = null
    }

    private fun rescan() {
        stopScan()
        btFound.clear(); p2pPeers = emptyList(); found = emptyList()
        startScan()
    }

    /** Wi-Fi Direct connected: call the phone we picked. */
    private fun onGroup(info: WifiP2pInfo) {
        val name = dialing ?: return
        dialing = null
        if (!info.isGroupOwner) {
            val ip = info.groupOwnerAddress?.hostAddress ?: return
            startSvc(CallService.A_CALL_WIFI, ip, name)
        } else {
            Thread {
                var ip: String? = null
                for (k in 0 until 10) {
                    ip = WifiDiscovery.find().firstOrNull()?.first
                    if (ip != null) break
                    try { Thread.sleep(500) } catch (_: Exception) {}
                }
                handler.post {
                    if (ip != null) startSvc(CallService.A_CALL_WIFI, ip, name)
                    else Toast.makeText(this, "Could not reach the other phone", Toast.LENGTH_LONG).show()
                }
            }.start()
        }
    }

    // ───── permissions ─────
    private fun need(bt: Boolean): List<String> {
        val l = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) l.add(Manifest.permission.RECORD_AUDIO)
        fun ask(p: String) { if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) l.add(p) }
        if (bt) {
            if (Build.VERSION.SDK_INT >= 31) { ask(Manifest.permission.BLUETOOTH_CONNECT); ask(Manifest.permission.BLUETOOTH_SCAN) }
            else ask(Manifest.permission.ACCESS_FINE_LOCATION)
        } else {
            if (Build.VERSION.SDK_INT >= 33) ask(Manifest.permission.NEARBY_WIFI_DEVICES) else ask(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33) ask(Manifest.permission.POST_NOTIFICATIONS)
        return l
    }

    private fun withPerms(bt: Boolean, go: () -> Unit) {
        val n = need(bt)
        if (n.isEmpty()) { go(); return }
        pending = go
        requestPermissions(n.toTypedArray(), 5)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == 6) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCamera()
            return
        }
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val btOk = Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val p = pending
        pending = null
        if (mic && (link != CallLink.BLUETOOTH || btOk)) p?.invoke()
        else Toast.makeText(this, "Microphone" + (if (link == CallLink.BLUETOOTH) " and Bluetooth" else "") + " permission is required", Toast.LENGTH_LONG).show()
        renderedKey = ""
    }

    private fun startSvc(action: String, addr: String? = null, name: String? = null) {
        val i = Intent(this, CallService::class.java).setAction(action)
        if (addr != null) i.putExtra(CallService.X_ADDR, addr)
        if (name != null) i.putExtra(CallService.X_NAME, name)
        startForegroundService(i)
    }

    // ───── video ─────
    private fun startCamera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 6)
            return
        }
        camera?.stop()
        camera = CallCamera(this, front) { CallSession.sendVideo(it) }.also { it.start() }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        renderedKey = ""
    }

    private fun stopCamera() {
        val c = camera ?: return
        camera = null
        c.stop()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Thread { try { CallSession.sendVideo(ByteArray(0)) } catch (_: Exception) {} }.start()
        renderedKey = ""
    }

    private fun showCall() {
        val v = CallSession.remoteVideo?.takeIf { System.currentTimeMillis() - CallSession.remoteVideoAt < 3000 }
        if (v !== shownVideo) {
            shownVideo = v
            val bmp = v?.let { BitmapFactory.decodeByteArray(it, 1, it.size - 1) }
            remoteView?.visibility = if (bmp == null) View.GONE else View.VISIBLE
            if (v != null && bmp != null) {
                val m = Matrix().apply { postRotate(v[0] * 90f) }
                remoteView?.setImageBitmap(Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true))
            }
        }
        if (CallSession.messages.size != shownMessages) {
            shownMessages = CallSession.messages.size
            chatView?.text = CallSession.messages.takeLast(50).joinToString("\n")
        }
    }

    // ───── screen ─────
    private fun tick() {
        val s = CallSession.state
        val key = s.name + "|" + found.size + "|" + finding + "|" + CallSession.info + "|" + CallSession.muted +
            "|" + CallSession.speaker + "|" + CallSession.peerName + "|" + btFound.size + "|" + btScanning + "|" + p2pPeers.size + "|" + dialing + "|" + (camera != null)
        if (key != renderedKey) { renderedKey = key; render() }
        if (s != CallState.CONNECTED) stopCamera()
        if (s == CallState.CONNECTED) {
            showCall()
            val sec = ((System.currentTimeMillis() - CallSession.connectedAt) / 1000).toInt()
            timerView?.text = String.format("%02d:%02d", sec / 60, sec % 60)
            levelBar?.progress = minOf(100, ((CallSession.engine?.level ?: 0f) * 1500f).toInt())
        }
    }

    private fun render() {
        content.removeAllViews()
        remoteView = null; chatView = null; shownVideo = null; shownMessages = -1
        timerView = null
        levelBar = null
        when (CallSession.state) {
            CallState.IDLE, CallState.ENDED, CallState.WAITING -> renderIdle()
            CallState.CALLING -> {
                add(label("Calling " + CallSession.peerName + "…", 22f, bold = true), top = 30)
                add(label("Waiting for the other person to answer", 13f, grey))
                add(button("Cancel", "#D64545") { CallSession.hangup() }, 56, 26)
            }
            CallState.INCOMING -> {
                add(label("Incoming call", 24f, bold = true), top = 30)
                add(label(CallSession.peerName, 18f, Color.parseColor("#5CC9BC")))
                add(button("Answer", "#1FA971") { CallSession.answer() }, 64, 26)
                add(button("Decline", "#D64545") { CallSession.decline() }, 56, 12)
            }
            CallState.CONNECTED -> {
                add(label(CallSession.peerName.ifBlank { "Connected" }, 22f, bold = true), top = 30)
                val tv = label("00:00", 34f, Color.parseColor("#5CC9BC"), true)
                timerView = tv
                add(tv)
                val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
                levelBar = pb
                add(pb, top = 14)
                add(label("Your voice level", 11f, grey), top = 2)
                add(button(if (CallSession.muted) "Unmute" else "Mute", if (CallSession.muted) "#F5B942" else "#26303A") { CallSession.changeMuted(!CallSession.muted) }, 52, 22)
                add(button(if (CallSession.speaker) "Speaker: ON" else "Speaker: OFF", if (CallSession.speaker) "#2D7FF9" else "#26303A") { CallSession.changeSpeaker(!CallSession.speaker) }, 52, 10)
                val iv = ImageView(this).apply { adjustViewBounds = true; visibility = View.GONE }
                remoteView = iv
                add(iv, 320, 14)
                add(button(if (camera != null) "Video: ON" else "Video: OFF", if (camera != null) "#2D7FF9" else "#26303A") {
                    if (camera != null) stopCamera() else startCamera()
                }, 52, 10)
                if (camera != null) add(button("Switch camera", "#26303A") { front = !front; startCamera() }, 48, 10)
                add(button("Hang up", "#D64545") { CallSession.hangup() }, 60, 12)
                val chat = label("", 15f)
                chatView = chat
                add(chat, top = 16)
                (draft.parent as? ViewGroup)?.removeView(draft)
                add(draft, top = 8)
                add(button("Send", "#1FA971") {
                    val m = draft.text.toString().trim()
                    if (m.isNotEmpty()) { CallSession.sendText(m); draft.setText("") }
                }, 48, 6)
            }
        }
    }

    private fun renderIdle() {
        if (CallSession.state == CallState.ENDED && CallSession.info.isNotBlank())
            add(label(CallSession.info, 14f, Color.parseColor("#F5B942")), top = 18)
        if (link == CallLink.WIFI) idleWifi() else idleBt()
    }

    private fun idleWifi() {
        add(label("Phones nearby", 16f, bold = true), top = 22)
        add(label(if (dialing != null) "Connecting… the other phone may ask to accept once." else
            "Tap a phone to call it. Both phones need BMS installed and Wi-Fi on.", 12f, grey), top = 4)
        for (d in p2pPeers) {
            val n = d.deviceName.ifBlank { d.deviceAddress }
            add(button("Call $n", "#26303A") {
                withPerms(false) {
                    dialing = n; renderedKey = ""
                    direct?.connect(d.deviceAddress) { ok ->
                        handler.post { if (!ok) { dialing = null; Toast.makeText(this, "Could not connect to $n", Toast.LENGTH_LONG).show() }; renderedKey = "" }
                    }
                }
            }, 52, 8)
        }
        for ((ip, name) in found) {
            add(button("Call $name  (same Wi-Fi)", "#26303A") { withPerms(false) { startSvc(CallService.A_CALL_WIFI, ip, name) } }, 52, 8)
        }
        if (p2pPeers.isEmpty() && found.isEmpty()) add(label(if (finding) "Looking for phones…" else "No phones found yet.", 13f, grey), top = 8)
        add(button("Search again", "#2D7FF9") { rescan() }, 48, 14)
        add(button("Open Wi-Fi settings", "#26303A") { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }, 44, 10)
    }

    @SuppressLint("MissingPermission")
    private fun idleBt() {
        add(label("Phones nearby", 16f, bold = true), top = 22)
        val btOk = Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val ad = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (ad == null) { add(label("This phone has no Bluetooth.", 13f, grey), top = 8); return }
        if (!btOk) {
            add(label("Bluetooth permission is needed to find phones.", 13f, grey), top = 8)
            add(button("Allow", "#2D7FF9") { withPerms(true) { begin() } }, 48, 8)
            return
        }
        if (!ad.isEnabled) {
            add(label("Turn Bluetooth on first.", 13f, Color.parseColor("#F5B942")), top = 8)
            add(button("Turn on Bluetooth", "#2D7FF9") { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }, 48, 8)
            return
        }
        add(label(if (btScanning) "Looking for phones…" else "Tap a phone to call it. Both phones need BMS installed.", 12f, grey), top = 4)
        for ((addr, n) in btFound) {
            add(button("Call $n", "#26303A") { withPerms(true) { startSvc(CallService.A_CALL_BT, addr, n) } }, 52, 8)
        }
        if (btFound.isEmpty() && !btScanning) add(label("No phones found yet.", 13f, grey), top = 8)
        add(button("Search again", "#2D7FF9") { rescan() }, 48, 14)
    }
}
