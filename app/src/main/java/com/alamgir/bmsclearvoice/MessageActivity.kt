package com.alamgir.bmsclearvoice

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.alamgir.bmsclearvoice.Ui.avatar
import com.alamgir.bmsclearvoice.Ui.dp
import com.alamgir.bmsclearvoice.Ui.icon
import com.alamgir.bmsclearvoice.Ui.text
import java.io.File

/** One chat: header with call buttons, bubbles, message bar. */
class MessageActivity : Activity() {
    private lateinit var peerName: String
    private var current: Messages.Peer? = null
    private val h = Handler(Looper.getMainLooper())
    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var progress: TextView
    private lateinit var input: EditText
    private lateinit var voice: TextView
    private var recorder: MediaRecorder? = null
    private var voiceFile: File? = null
    private var voicePeer: Messages.Peer? = null
    private var filePeer: Messages.Peer? = null
    private var shown = -1L
    private val ticker = object : Runnable {
        override fun run() { show(); h.postDelayed(this, 700) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        peerName = intent.getStringExtra("peer") ?: run { finish(); return }
        current = Messages.Peer(peerName, intent.getBooleanExtra("bt", false), intent.getStringExtra("address"))
        Ui.lightBars(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#F3EEE7")) }
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Color.WHITE); setPadding(0, dp(8), dp(4), dp(8))
        }
        top.addView(icon("←", 24f) { finish() })
        top.addView(avatar(peerName, 40))
        val who = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
        who.addView(text(peerName, 18f).apply { maxLines = 1 })
        status = text("", 12f, Ui.GREY)
        who.addView(status)
        top.addView(who, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(icon("📹", 20f) { call(true) })
        top.addView(icon("📞", 20f) { call(false) })
        top.addView(icon("⋮", 24f) { search() })
        root.addView(top)

        chat = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8)) }
        scroll = ScrollView(this).apply { addView(chat) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        progress = text("", 12f, Ui.GREY).apply { setPadding(dp(16), 0, 0, 0) }
        root.addView(progress)

        val bar = LinearLayout(this).apply { gravity = Gravity.BOTTOM; setPadding(dp(8), dp(4), dp(8), dp(8)) }
        val pill = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = Ui.round("#FFFFFF", dp(26).toFloat()) }
        input = EditText(this).apply {
            hint = "Message"; background = null; maxLines = 5; textSize = 17f
            setTextColor(Color.BLACK); setHintTextColor(Color.parseColor(Ui.GREY))
            setPadding(dp(18), dp(12), dp(4), dp(12))
        }
        pill.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        pill.addView(icon("📎", 20f) { attach() })
        pill.addView(icon("📷", 20f) { pickFiles("image/*") })
        bar.addView(pill, LinearLayout.LayoutParams(0, -2, 1f))
        voice = icon("🎤", 20f, "#FFFFFF") {
            if (recorder == null && input.text.toString().isNotBlank()) send() else record()
        }.apply { background = Ui.round("#111B21", dp(26).toFloat()) }
        bar.addView(voice, LinearLayout.LayoutParams(dp(50), dp(50)).apply { leftMargin = dp(8) })
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { if (recorder == null) voice.text = if (s.isNullOrBlank()) "🎤" else "➤" }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        root.addView(bar)
        setContentView(root)
        Messages.listen(this)
        search()
    }

    /** refresh the other phone's address */
    private fun search() {
        status.text = "searching…"
        Thread {
            val found = Messages.discover(applicationContext).firstOrNull { it.name == peerName }
            h.post {
                if (found != null) current = found
                val c = current
                status.text = if (c?.address == null) "not nearby · tap ⋮ to search again"
                    else "nearby · " + if (c.bt) "Bluetooth" else "Wi-Fi"
            }
        }.start()
    }

    override fun onResume() { super.onResume(); h.post(ticker) }
    override fun onPause() { h.removeCallbacks(ticker); stopRecording(false); super.onPause() }

    private fun show() {
        progress.text = Messages.status
        val items = Messages.history(this, peerName)
        val key = (items.lastOrNull()?.time ?: 0L) * 1000 + items.size
        if (key == shown) return
        shown = key
        chat.removeAllViews()
        for (m in items) {
            val bubble = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.round(if (m.me) "#D9FDD3" else "#FFFFFF", dp(16).toFloat())
                setPadding(dp(12), dp(8), dp(12), dp(6))
            }
            val uri = m.uri
            val body = text(if (uri == null) m.text else "📄 " + m.text, 16f).apply {
                maxWidth = (resources.displayMetrics.widthPixels * 0.74).toInt()
                if (uri != null) {
                    setTypeface(null, Typeface.BOLD)
                    setOnClickListener { HomeView.openFile(this@MessageActivity, Uri.parse(uri), m.mime) }
                }
            }
            bubble.addView(body)
            bubble.addView(text(Messages.clock(m.time) + if (m.me) "  ✓✓" else "", 11f, Ui.GREY).apply { gravity = Gravity.END },
                LinearLayout.LayoutParams(-1, -2))
            chat.addView(bubble, LinearLayout.LayoutParams(-2, -2).apply {
                gravity = if (m.me) Gravity.END else Gravity.START
                topMargin = dp(6)
            })
        }
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    /** the chosen phone, only if it is nearby right now */
    private fun target(): Messages.Peer? {
        val p = current?.takeIf { it.address != null }
        if (p == null) toast("This phone is not nearby. Tap ⋮ to search.")
        return p
    }

    private fun call(video: Boolean) {
        val p = target() ?: return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            return
        }
        CallSession.wantVideo = video
        startForegroundService(Intent(this, CallService::class.java)
            .setAction(if (p.bt) CallService.A_CALL_BT else CallService.A_CALL_WIFI)
            .putExtra(CallService.X_ADDR, p.address).putExtra(CallService.X_NAME, p.name))
    }

    private fun attach() {
        AlertDialog.Builder(this).setItems(arrayOf("Files", "App")) { _, i -> if (i == 0) pickFiles("*/*") else pickApp() }.show()
    }

    private fun send() {
        val text = input.text.toString().trim().take(1000)
        val p = target() ?: return
        input.setText("")
        Thread {
            if (!Messages.send(applicationContext, p.bt, p.address!!, p.name, text)) h.post {
                input.setText(text)
                toast("Not sent. Open BMS on the other phone.")
            }
        }.start()
    }

    private fun sendAll(p: Messages.Peer, make: () -> List<Messages.Source>) {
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
        voice.text = "⏹"; input.hint = "Recording… tap ⏹ to send"
    }

    private fun stopRecording(send: Boolean) {
        val r = recorder ?: return
        recorder = null
        val good = try { r.stop(); true } catch (_: Exception) { false }
        r.release()
        voice.text = "🎤"; input.hint = "Message"
        val f = voiceFile ?: return
        val p = voicePeer ?: return
        if (send && good) sendAll(p) { listOf(Messages.Source(f.name, "audio/mp4", f.length()) { f.inputStream() }) }
    }

    // ───── any file ─────
        private fun pickFiles(type: String) {
        filePeer = target() ?: return
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType(type)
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
