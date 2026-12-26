package com.alamgir.bmsclearvoice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.media.MediaRecorder
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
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
    private lateinit var chat: LinearLayout
    private lateinit var progress: TextView
    private lateinit var voice: Button
    private var recorder: MediaRecorder? = null
    private var voiceFile: File? = null
    private var voicePeer: Peer? = null
    private var shown = ""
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
        chat = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(chat)
        progress = label("", 13f)
        root.addView(progress)
        input = EditText(this).apply { hint = "Write a message"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY) }
        root.addView(input)
        root.addView(button("Send", "#1FA971") { send() })
        voice = button("Record voice message", "#26303A") { record() }
        root.addView(voice)
        root.addView(button("Send files", "#26303A") { pickFiles() })
        root.addView(button("Send an app", "#26303A") { pickApp() })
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
    override fun onPause() { h.removeCallbacks(ticker); stopRecording(false); super.onPause() }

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
        progress.text = Messages.status
        val p = current ?: return
        title.text = p.name
        val items = Messages.history(this, p.name)
        val key = p.name + items.size + (items.lastOrNull()?.let { it.text + it.uri } ?: "")
        if (key == shown) return
        shown = key
        chat.removeAllViews()
        for (m in items) {
            val who = if (m.me) "Me" else p.name
            val uri = m.uri
            if (uri == null) chat.addView(label("$who: ${m.text}", 16f).apply { setPadding(0, dp(6), 0, dp(6)) })
            else chat.addView(button("$who: ${m.text}  (tap to open)", "#1B3A4B") { open(Uri.parse(uri), m.mime) })
        }
    }

    private fun open(uri: Uri, mime: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            toast("No app can open this file. Look in Downloads/BMS.")
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    /** the chosen phone, only if it is nearby right now */
    private fun target(): Peer? {
        val p = current?.takeIf { it.address != null }
        if (p == null) toast("Choose a phone that is nearby")
        return p
    }

    private fun sendAll(p: Peer, make: () -> List<Messages.Source>) {
        val c = applicationContext
        Thread {
            val ok = try { make().all { Messages.send(c, p.bt, p.address!!, p.name, "", it) } } catch (_: Exception) { false }
            if (!ok) h.post { toast("Not sent. Open BMS on the other phone.") }
        }.start()
    }

    // ───── voice message ─────
    @Suppress("DEPRECATION")
    private fun record() {
        if (recorder != null) { stopRecording(true); return }
        val p = target() ?: return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            return
        }
        val f = File(cacheDir, "voice_${System.currentTimeMillis()}.m4a")
        val r = MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(32000)
            r.setAudioSamplingRate(16000)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
        } catch (_: Exception) {
            r.release()
            toast("Cannot open the microphone")
            return
        }
        recorder = r; voiceFile = f; voicePeer = p
        voice.text = "Stop and send"
    }

    private fun stopRecording(send: Boolean) {
        val r = recorder ?: return
        recorder = null
        val good = try { r.stop(); true } catch (_: Exception) { false }
        r.release()
        voice.text = "Record voice message"
        val f = voiceFile ?: return
        val p = voicePeer ?: return
        if (send && good) sendAll(p) { listOf(Messages.Source(f.name, "audio/mp4", f.length()) { f.inputStream() }) }
    }

    // ───── any file ─────
    private var filePeer: Peer? = null

    private fun pickFiles() {
        filePeer = target() ?: return
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 3)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code != 3 || result != RESULT_OK) return
        val p = filePeer ?: return
        val uris = ArrayList<Uri>()
        data?.clipData?.let { for (i in 0 until it.itemCount) uris.add(it.getItemAt(i).uri) }
        if (uris.isEmpty()) data?.data?.let { uris.add(it) }
        sendAll(p) { uris.map { source(it) } }
    }

    private fun source(uri: Uri): Messages.Source {
        var name = "file"
        var size = -1L
        contentResolver.query(uri, null, null, null, null)?.use {
            if (it.moveToFirst()) {
                val n = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val s = it.getColumnIndex(OpenableColumns.SIZE)
                if (n >= 0) name = it.getString(n) ?: name
                if (s >= 0 && !it.isNull(s)) size = it.getLong(s)
            }
        }
        val mime = contentResolver.getType(uri) ?: "application/octet-stream"
        if (size >= 0) return Messages.Source(name, mime, size) { contentResolver.openInputStream(uri)!! }
        // size unknown: copy first
        val f = File(cacheDir, "out_${System.currentTimeMillis()}")
        contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        return Messages.Source(name, mime, f.length()) { f.inputStream() }
    }

    // ───── installed apps ─────
    private fun pickApp() {
        val p = target() ?: return
        val pm = packageManager
        // apps installed in several parts (split APKs) cannot be passed on as one file
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.applicationInfo }
            .filter { it.splitSourceDirs.isNullOrEmpty() }
            .distinctBy { it.packageName }
            .map { pm.getApplicationLabel(it).toString() to File(it.sourceDir) }
            .sortedBy { it.first.lowercase() }
        AlertDialog.Builder(this).setTitle("Send which app?")
            .setItems(apps.map { it.first }.toTypedArray()) { _, i ->
                val (name, f) = apps[i]
                sendAll(p) { listOf(Messages.Source("$name.apk", "application/vnd.android.package-archive", f.length()) { f.inputStream() }) }
            }.show()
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
