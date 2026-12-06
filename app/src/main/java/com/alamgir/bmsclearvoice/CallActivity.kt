package com.alamgir.bmsclearvoice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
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
    private var ipText = ""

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
        if (link == CallLink.BLUETOOTH) withPerms(true) { renderedKey = "" }
        if (CallService.isReady(this) && need(true).isEmpty()) CallService.startReady(this)
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { handler.removeCallbacks(ticker); super.onPause() }

    // ───── permissions ─────
    private fun need(bt: Boolean): List<String> {
        val l = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) l.add(Manifest.permission.RECORD_AUDIO)
        if (bt && Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            l.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            l.add(Manifest.permission.POST_NOTIFICATIONS)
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

    // ───── screen ─────
    private fun tick() {
        val s = CallSession.state
        val key = s.name + "|" + found.size + "|" + finding + "|" + CallSession.info + "|" + CallSession.muted +
            "|" + CallSession.speaker + "|" + CallSession.peerName
        if (key != renderedKey) { renderedKey = key; render() }
        if (s == CallState.CONNECTED) {
            val sec = ((System.currentTimeMillis() - CallSession.connectedAt) / 1000).toInt()
            timerView?.text = String.format("%02d:%02d", sec / 60, sec % 60)
            levelBar?.progress = minOf(100, ((CallSession.engine?.level ?: 0f) * 1500f).toInt())
        }
    }

    private fun render() {
        content.removeAllViews()
        timerView = null
        levelBar = null
        when (CallSession.state) {
            CallState.IDLE, CallState.ENDED -> renderIdle()
            CallState.WAITING -> {
                add(label(if (CallService.isReady(this)) "Ready for calls" else "Waiting for a call…", 22f, bold = true), top = 30)
                if (CallSession.link == CallLink.WIFI) {
                    val ips = WifiDiscovery.localIps()
                    add(label(if (ips.isEmpty()) "Connect to Wi-Fi (or turn on hotspot) first" else "This phone: " + ips.joinToString(", "), 15f, Color.parseColor("#F5B942")))
                    add(label("The other phone can find this one automatically, or enter this address.", 12f, grey))
                } else add(label("Keep this screen open. On the other phone: Bluetooth Call > pick this phone.", 13f, grey))
                if (CallService.isReady(this)) {
                    add(label("Ready: rings on Wi-Fi and Bluetooth calls. You can close the app.", 13f, grey), top = 6)
                    add(button("Turn off ready mode", "#D64545") { startSvc(CallService.A_READY_OFF) }, 56, 26)
                } else add(button("Cancel", "#D64545") { CallSession.hangup() }, 56, 26)
            }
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
                add(button("Hang up", "#D64545") { CallSession.hangup() }, 60, 20)
            }
        }
    }

    private fun renderIdle() {
        if (CallSession.state == CallState.ENDED && CallSession.info.isNotBlank())
            add(label(CallSession.info, 14f, Color.parseColor("#F5B942")), top = 18)
        if (link == CallLink.WIFI) idleWifi() else idleBt()
    }

    private fun idleWifi() {
        add(label("Receive a call", 16f, bold = true), top = 22)
        add(label("Just stay connected to Wi-Fi (or hotspot). This phone rings when someone calls, like a SIM call.", 12f, grey), top = 4)
        add(button("Turn on: ready for calls (Wi-Fi + Bluetooth)", "#1FA971") { withPerms(true) { startSvc(CallService.A_READY) } }, 56, 8)
        val ips = WifiDiscovery.localIps()
        add(label(if (ips.isEmpty()) "Not on Wi-Fi yet: connect to Wi-Fi or turn on hotspot." else "This phone: " + ips.joinToString(", "), 12f, grey), top = 4)

        add(label("Call a phone", 16f, bold = true), top = 24)
        add(button(if (finding) "Looking…" else "Find phones on this Wi-Fi", "#2D7FF9") {
            if (!finding) {
                finding = true; renderedKey = ""
                Thread {
                    val r = WifiDiscovery.find()
                    handler.post { found = r; finding = false; renderedKey = "" }
                }.start()
            }
        }, 52, 8)
        for ((ip, name) in found) {
            add(button("Call $name  ($ip)", "#26303A") { withPerms(false) { startSvc(CallService.A_CALL_WIFI, ip, name) } }, 52, 8)
        }
        if (!finding && found.isEmpty()) add(label("The other phone must be on \"Wait for a call\".", 12f, grey), top = 4)
        add(label("Or type its address:", 12f, grey), top = 14)
        val box = EditText(this).apply {
            hint = "192.168.0.10"
            setHintTextColor(grey); setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(ipText)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { ipText = s?.toString() ?: "" }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        add(box, top = 4)
        add(button("Call", "#26303A") {
            val ip = ipText.trim()
            if (ip.isEmpty()) Toast.makeText(this, "Enter the other phone's address", Toast.LENGTH_SHORT).show()
            else withPerms(false) { startSvc(CallService.A_CALL_WIFI, ip, ip) }
        }, 52, 8)
    }

    @SuppressLint("MissingPermission")
    private fun idleBt() {
        add(label("Receive a call", 16f, bold = true), top = 22)
        add(label("Keep Bluetooth on and phones paired. This phone rings when a paired BMS phone calls.", 12f, grey), top = 4)
        add(button("Turn on: ready for calls", "#1FA971") { withPerms(true) { startSvc(CallService.A_READY) } }, 56, 8)
        add(label("Pair the two phones first in Bluetooth settings.", 12f, grey), top = 4)

        add(label("Call a paired phone", 16f, bold = true), top = 24)
        val btOk = Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val ad = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (ad == null) { add(label("This phone has no Bluetooth.", 13f, grey), top = 8); return }
        if (!btOk) {
            add(label("Bluetooth permission is needed to list paired phones.", 13f, grey), top = 8)
            add(button("Allow", "#2D7FF9") { withPerms(true) { renderedKey = "" } }, 48, 8)
            return
        }
        if (!ad.isEnabled) { add(label("Turn Bluetooth on first.", 13f, Color.parseColor("#F5B942")), top = 8); return }
        val devs = try { ad.bondedDevices.toList() } catch (_: Exception) { emptyList() }
        if (devs.isEmpty()) add(label("No paired phones yet.", 13f, grey), top = 8)
        for (d in devs) {
            val n = try { d.name ?: d.address } catch (_: Exception) { d.address }
            add(button("Call $n", "#26303A") { withPerms(true) { startSvc(CallService.A_CALL_BT, d.address, n) } }, 52, 8)
        }
        add(button("Open Bluetooth settings", "#26303A") { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }, 44, 14)
    }
}
