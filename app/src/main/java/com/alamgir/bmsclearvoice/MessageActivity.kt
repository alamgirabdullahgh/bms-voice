package com.alamgir.bmsclearvoice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Pick a phone, read and send messages. No call is made. */
class MessageActivity : Activity() {
    private class Peer(val name: String, val bt: Boolean, val address: String?)

    private val h = Handler(Looper.getMainLooper())
    private var current: Peer? = null
    private lateinit var list: LinearLayout
    private lateinit var title: TextView
    private lateinit var chat: TextView
    private lateinit var input: EditText
    private val ticker = object : Runnable {
        override fun run() { show(); h.postDelayed(this, 700) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun label(s: String, sp: Float) = TextView(this).apply { text = s; textSize = sp; setTextColor(Color.WHITE) }
    private fun button(s: String, color: String, onClick: () -> Unit) = Button(this).apply {
        text = s; setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor(color))
        setOnClickListener { onClick() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(36), dp(22), dp(24))
        }
        root.addView(label("Message", 26f))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        root.addView(button("Search phones", "#2D7FF9") { search() })
        title = label("Tap a phone above", 18f).apply { setPadding(0, dp(18), 0, dp(8)) }
        root.addView(title)
        chat = label("", 16f)
        root.addView(chat)
        input = EditText(this).apply { hint = "Write a message"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY) }
        root.addView(input)
        root.addView(button("Send", "#1FA971") { send() })
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.parseColor("#101418")); addView(root) })

        val need = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) need.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) need.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) ready() else requestPermissions(missing.toTypedArray(), 1)
        intent.getStringExtra("peer")?.let { current = Peer(it, false, null) }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) = ready()

    private fun ready() {
        CallService.startReady(this)
        Messages.listen(this)
        search()
    }

    override fun onResume() { super.onResume(); h.post(ticker) }
    override fun onPause() { h.removeCallbacks(ticker); super.onPause() }

    @SuppressLint("MissingPermission")
    private fun search() {
        list.removeAllViews()
        list.addView(label("Searching…", 13f))
        Thread {
            val peers = ArrayList<Peer>()
            for ((ip, name) in WifiDiscovery.find()) peers.add(Peer(name, false, ip))
            try {
                val ad = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
                if (ad != null && ad.isEnabled) for (d in ad.bondedDevices) peers.add(Peer(d.name ?: d.address, true, d.address))
            } catch (_: Exception) {}
            h.post {
                list.removeAllViews()
                for (p in peers) add(p, if (p.bt) "Bluetooth" else "Wi-Fi")
                for (n in Messages.peers(this)) if (peers.none { it.name == n }) add(Peer(n, false, null), "old messages")
                if (list.childCount == 0) list.addView(label("No phones found. Use the same Wi-Fi/hotspot, or pair by Bluetooth.", 13f))
                // a chat opened from a notification gets its address once the phone is found
                current?.let { c -> if (c.address == null) peers.firstOrNull { it.name == c.name }?.let { current = it } }
            }
        }.start()
    }

    private fun add(p: Peer, how: String) {
        list.addView(button("${p.name}  ($how)", "#26303A") { current = p; show() })
    }

    private fun show() {
        val p = current ?: return
        title.text = p.name
        val s = Messages.history(this, p.name).joinToString("\n\n")
        if (chat.text.toString() != s) chat.text = s
    }

    private fun send() {
        val p = current
        val text = input.text.toString().trim().take(1000)
        if (text.isEmpty()) return
        val address = p?.address
        if (p == null || address == null) {
            Toast.makeText(this, "Choose a phone that is nearby", Toast.LENGTH_LONG).show()
            return
        }
        input.setText("")
        Thread {
            if (!Messages.send(applicationContext, p.bt, address, p.name, text)) h.post {
                input.setText(text)
                Toast.makeText(this, "Not sent. Open BMS on the other phone.", Toast.LENGTH_LONG).show()
            }
        }.start()
    }
}
