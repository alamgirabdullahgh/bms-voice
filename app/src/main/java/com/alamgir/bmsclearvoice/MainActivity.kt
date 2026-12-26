package com.alamgir.bmsclearvoice

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var radioPhone: RadioButton
    private lateinit var radioBt: RadioButton
    private lateinit var btStatus: TextView
    private lateinit var gateText: TextView
    private lateinit var meter: ProgressBar
    private lateinit var errorText: TextView
    private lateinit var startBtn: Button
    private lateinit var tip: TextView
    private lateinit var audioManager: AudioManager
    private lateinit var verText: TextView
    private lateinit var updBtn: Button
    private lateinit var shareBtn: Button

    // ───── অ্যাপের নিজের আপডেট (daily-ruqyah-এর মতো) ─────
    @Volatile private var newer: BgUpdater.Info? = null
    @Volatile private var updBusy = false
    @Volatile private var updPct = 0
    private var canInstall = true
    private var pendingPerm = false
    private var lastCheck = 0L

    private val ticker = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 80) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, sp: Float, color: Int = Color.WHITE, bold: Boolean = false) =
        TextView(this).apply {
            text = s; textSize = sp; setTextColor(color)
            if (bold) setTypeface(null, Typeface.BOLD)
        }

    private fun seek(max: Int, init: Int, cb: (Int) -> Unit) = SeekBar(this).apply {
        this.max = max; progress = init
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) = cb(p)
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        // Wi-Fi calls: be ready to receive without pressing anything (needs mic permission once)
        if (CallService.isReady(this) && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            && CallSession.state != CallState.CONNECTED) CallService.startReady(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(36), dp(22), dp(24))
            setBackgroundColor(Color.parseColor("#101418"))
        }
        root.addView(text("BMS", 28f, bold = true))
        verText = text("", 12f, Color.parseColor("#8A99A8"))
        root.addView(verText)
        root.addView(text("Bluetooth  \u2022  Microphone  \u2022  Speaker", 13f, Color.parseColor("#8A99A8")))

        val group = RadioGroup(this).apply { setPadding(0, dp(22), 0, 0) }
        radioPhone = RadioButton(this).apply {
            text = "Phone Speaker  (mouth to speaker)"; setTextColor(Color.WHITE); textSize = 16f; id = View.generateViewId()
        }
        radioBt = RadioButton(this).apply {
            text = "Bluetooth Speaker"; setTextColor(Color.WHITE); textSize = 16f; id = View.generateViewId()
        }
        group.addView(radioPhone); group.addView(radioBt)
        radioPhone.isChecked = true
        group.setOnCheckedChangeListener { _, _ -> refresh() }
        root.addView(group)

        btStatus = text("", 14f, Color.parseColor("#F5B942")).apply { setPadding(dp(4), dp(4), 0, 0) }
        root.addView(btStatus)

        root.addView(text("Mic level", 13f, Color.parseColor("#8A99A8")).apply { setPadding(0, dp(22), 0, dp(4)) })
        meter = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        root.addView(meter)
        gateText = text("Gate: silent", 14f, Color.parseColor("#8A99A8")).apply { setPadding(0, dp(4), 0, 0) }
        root.addView(gateText)

        val sensLabel = text("Noise filter strength: ${Settings.sensitivity}%", 14f).apply { setPadding(0, dp(22), 0, 0) }
        root.addView(sensLabel)
        root.addView(seek(100, Settings.sensitivity) {
            Settings.sensitivity = it; sensLabel.text = "Mic sensitivity: $it%"
        })
        sensLabel.text = "Mic sensitivity: ${Settings.sensitivity}%"
        root.addView(text("Lower = voice must be closer to the phone (far sound ignored), higher = picks up from farther",
            11f, Color.parseColor("#8A99A8")))

        val volLabel = text("Volume: ${Settings.volume}%", 14f).apply { setPadding(0, dp(18), 0, 0) }
        root.addView(volLabel)
        root.addView(seek(500, Settings.volume) { Settings.volume = it; volLabel.text = "Volume: $it%" })

        startBtn = Button(this).apply {
            textSize = 20f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
            setOnClickListener { onStartStop() }
        }
        root.addView(startBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(64)).apply { topMargin = dp(28) })

        errorText = text("", 14f, Color.parseColor("#FF6B6B")).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, 0) }
        root.addView(errorText)
        tip = text("", 12f, Color.parseColor("#8A99A8")).apply { setPadding(0, dp(14), 0, 0) }
        root.addView(tip)

        root.addView(text("Talk to another phone", 14f, Color.parseColor("#8A99A8")).apply { setPadding(0, dp(26), 0, dp(6)) })
        val callRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun callBtn(label: String, linkName: String) = Button(this).apply {
            text = label; textSize = 15f; setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2D7FF9"))
            setOnClickListener { armCall(linkName) }
        }
        callRow.addView(callBtn("Bluetooth Call", "bt"), LinearLayout.LayoutParams(0, dp(52), 1f).apply { rightMargin = dp(6) })
        callRow.addView(callBtn("Wi-Fi Call", "wifi"), LinearLayout.LayoutParams(0, dp(52), 1f).apply { leftMargin = dp(6) })
        root.addView(callRow)
        updBtn = Button(this).apply {
            textSize = 16f; setTextColor(Color.WHITE); visibility = View.GONE
            setBackgroundColor(Color.parseColor("#2D7FF9"))
            setOnClickListener { doUpdate(false) }
        }
        root.addView(updBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(18) })
        shareBtn = Button(this).apply {
            text = "Share app"; textSize = 14f; setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#26303A"))
            setOnClickListener { shareApp() }
        }
        root.addView(shareBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(10) })
        try { verText.text = "BMS v" + packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) {}

        // the old home options now live in a sidebar; the chat list is the home page
        val side = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#101418")); addView(root)
            visibility = View.GONE; isClickable = true
        }
        val shade = View(this).apply { setBackgroundColor(Color.parseColor("#99000000")); visibility = View.GONE }
        fun menu(open: Boolean) {
            val v = if (open) View.VISIBLE else View.GONE
            side.visibility = v; shade.visibility = v
        }
        closeMenu = { if (side.visibility == View.VISIBLE) { menu(false); true } else false }
        shade.setOnClickListener { menu(false) }
        val hv = HomeView(this, { menu(true) }, { shareApp() })
        home = hv
        Ui.lightBars(this)
        setContentView(FrameLayout(this).apply {
            addView(hv.view)
            addView(shade)
            addView(side, FrameLayout.LayoutParams((resources.displayMetrics.widthPixels * 0.85).toInt(), -1))
        })
        val need = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) need.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) need.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 78)
        CallService.startReady(this)
        Messages.listen(this)
        hv.find()
    }

    private var home: HomeView? = null
    private var closeMenu: () -> Boolean = { false }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() { if (!closeMenu()) super.onBackPressed() }

    private fun currentMode() = if (radioBt.isChecked) OutputMode.BLUETOOTH else OutputMode.PHONE_SPEAKER

    private fun refresh() {
        home?.tick(updBtn.visibility == View.VISIBLE)
        val running = VoiceService.isRunning()
        radioPhone.isEnabled = !running
        radioBt.isEnabled = !running

        val bt = findBluetoothOutput(audioManager)
        if (currentMode() == OutputMode.BLUETOOTH) {
            btStatus.visibility = View.VISIBLE
            btStatus.text = if (bt != null) "Connected: ${bt.productName}"
            else "No Bluetooth speaker found. Pair and connect it in phone Settings first."
            tip.text = "Your voice is picked up by the phone's mic and played on the Bluetooth speaker. " +
                "Keep the phone away from that speaker."
        } else {
            btStatus.visibility = View.GONE
            tip.text = "Tip: the phone's mic and speaker are close together. Keep the volume moderate " +
                "to avoid echo (feedback)."
        }

        startBtn.text = if (running) "STOP" else "START"
        startBtn.setBackgroundColor(Color.parseColor(if (running) "#D64545" else "#1FA971"))

        val e = VoiceService.engine
        meter.progress = if (running && e != null) minOf(100, (e.level * 1500f).toInt()) else 0
        gateText.text = if (running && e?.gateOpen == true) "Gate: OPEN (voice detected)" else "Gate: silent"
        gateText.setTextColor(Color.parseColor(if (running && e?.gateOpen == true) "#1FA971" else "#8A99A8"))
        errorText.text = if (running) "" else (VoiceService.lastError ?: "")
    }

    private fun onStartStop() {
        if (VoiceService.isRunning()) {
            stopService(Intent(this, VoiceService::class.java)); return
        }
        if (currentMode() == OutputMode.BLUETOOTH && findBluetoothOutput(audioManager) == null) {
            Toast.makeText(this, "Connect a Bluetooth speaker first", Toast.LENGTH_LONG).show(); return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            doStart()
        } else {
            val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
            requestPermissions(perms.toTypedArray(), 1)
        }
    }

    private var pendingArm: String? = null

    /** Opens the phone's own Bluetooth / Wi-Fi page. Choosing a phone there starts the call; Back returns here. */
    private fun armCall(link: String) {
        // Wi-Fi: কোনো নেটওয়ার্ক/পাসওয়ার্ড লাগে না; অ্যাপের ভেতরেই আশেপাশের ফোন (Wi-Fi Direct) দেখায়
        if (link == "wifi") { startActivity(Intent(this, CallActivity::class.java).putExtra("link", "wifi")); return }
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty()) { pendingArm = link; requestPermissions(need.toTypedArray(), 77); return }
        doArm(link)
    }

    private fun doArm(link: String) {
        try {
            startForegroundService(Intent(this, CallService::class.java)
                .setAction(if (link == "bt") CallService.A_ARM_BT else CallService.A_ARM_WIFI))
        } catch (_: Exception) {}
        try {
            startActivity(Intent(if (link == "bt") android.provider.Settings.ACTION_BLUETOOTH_SETTINGS else android.provider.Settings.ACTION_WIFI_SETTINGS))
        } catch (_: Exception) {}
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == 77) {
            val l = pendingArm; pendingArm = null
            if (l != null && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) doArm(l)
            else Toast.makeText(this, "Microphone permission is required", Toast.LENGTH_LONG).show()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) doStart()
        else Toast.makeText(this, "Microphone permission is required", Toast.LENGTH_LONG).show()
    }

    private fun doStart() {
        val bt = findBluetoothOutput(audioManager)
        val i = Intent(this, VoiceService::class.java)
            .putExtra(VoiceService.EXTRA_MODE, currentMode().name)
            .putExtra(VoiceService.EXTRA_OUTPUT_ID, bt?.id ?: -1)
        startForegroundService(i)
    }

    private fun shareApp() {
        try {
            val u = ApkShareProvider.uri(this)
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.android.package-archive"
                putExtra(Intent.EXTRA_STREAM, u)
                putExtra(Intent.EXTRA_SUBJECT, "BMS")
                clipData = android.content.ClipData.newRawUri(ApkShareProvider.NAME, u)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(i, "BMS শেয়ার করুন"))
        } catch (e: Exception) {
            Toast.makeText(this, "Share failed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showUpdate() {
        val n = newer
        val has = n != null && n.v > BgUpdater.cur(this)
        updBtn.visibility = if (has || updBusy) View.VISIBLE else View.GONE
        updBtn.isEnabled = !updBusy
        updBtn.text = when {
            updBusy -> if (updPct >= 100) "Installing…" else "Updating $updPct%"
            !canInstall -> "Allow update"
            else -> "Update"
        }
    }

    // ব্যাকগ্রাউন্ড থ্রেডে নতুন রিলিজ খোঁজে; পেলে (অনুমতি থাকলে) নিজে থেকেই বসায়
    private fun checkUpdate() {
        if (updBusy || UpdateService.running) return
        lastCheck = System.currentTimeMillis()
        Thread {
            try {
                val i = BgUpdater.fetch()
                newer = i
                handler.post {
                    canInstall = packageManager.canRequestPackageInstalls()
                    showUpdate()
                    val sp = BgUpdater.sp(this)
                    if (i.v > BgUpdater.cur(this) && canInstall && !updBusy && sp.getString("ui_auto", "") != i.tag) {
                        sp.edit().putString("ui_auto", i.tag).apply()
                        doUpdate(true)
                    }
                }
            } catch (e: Exception) {}
        }.start()
    }

    private fun doUpdate(auto: Boolean) {
        val n = newer ?: return
        if (updBusy) return
        canInstall = packageManager.canRequestPackageInstalls()
        if (!canInstall) {
            if (auto) return
            pendingPerm = true
            try {
                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (e: Exception) {}
            return
        }
        if (UpdateService.running) return
        updBusy = true; updPct = 0; showUpdate()
        // ডাউনলোড ফোরগ্রাউন্ড সার্ভিসে চলে: অ্যাপ মিনিমাইজ করলেও আপডেট চলতেই থাকে
        UpdateService.listener = BgUpdater.Pct { p -> updPct = p; handler.post { showUpdate() } }
        UpdateService.done = UpdateService.Done { ok ->
            UpdateService.listener = null; UpdateService.done = null
            handler.post {
                if (ok) { updPct = 100; handler.postDelayed({ updBusy = false; showUpdate() }, 60000) }
                else { updBusy = false; showUpdate(); Toast.makeText(this, "ব্যর্থ — আবার চাপুন", Toast.LENGTH_SHORT).show() }
            }
        }
        try {
            startForegroundService(Intent(this, UpdateService::class.java).putExtra("url", n.url))
        } catch (e: Exception) {
            UpdateService.listener = null; UpdateService.done = null
            updBusy = false; showUpdate()
        }
    }

    private val updTicker = object : Runnable {
        override fun run() { checkUpdate(); handler.postDelayed(this, 5000) }
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
        BgUpdater.fg = true
        BgUpdater.clearNotice(this)
        BgUpdater.schedule(this, 60 * 1000L) // ব্যাকগ্রাউন্ড আপডেট-পাহারা চালু
        if (pendingPerm && packageManager.canRequestPackageInstalls()) { pendingPerm = false; canInstall = true; doUpdate(false) }
        handler.post(updTicker)
    }
    override fun onPause() {
        BgUpdater.fg = false
        handler.removeCallbacks(updTicker)
        handler.removeCallbacks(ticker)
        super.onPause()
    }
}
