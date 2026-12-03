package com.alamgir.bmsclearvoice

import android.Manifest
import android.app.Activity
import android.content.Intent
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

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(36), dp(22), dp(24))
            setBackgroundColor(Color.parseColor("#101418"))
        }
        root.addView(text("BMS ClearVoice", 28f, bold = true))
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
        root.addView(text("Lower = ignores more background noise, higher = picks up softer voice",
            11f, Color.parseColor("#8A99A8")))

        val volLabel = text("Volume: ${Settings.volume}%", 14f).apply { setPadding(0, dp(18), 0, 0) }
        root.addView(volLabel)
        root.addView(seek(250, Settings.volume) { Settings.volume = it; volLabel.text = "Volume: $it%" })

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

        setContentView(ScrollView(this).apply { setBackgroundColor(Color.parseColor("#101418")); addView(root) })
    }

    private fun currentMode() = if (radioBt.isChecked) OutputMode.BLUETOOTH else OutputMode.PHONE_SPEAKER

    private fun refresh() {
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

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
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

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { handler.removeCallbacks(ticker); super.onPause() }
}
