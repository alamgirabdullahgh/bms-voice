package com.alamgir.bmsclearvoice

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Small helpers for the light chat-style screens. */
object Ui {
    const val GREEN = "#128C7E"
    const val GREY = "#667781"

    fun Activity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun round(color: String, radius: Float) = GradientDrawable().apply { setColor(Color.parseColor(color)); cornerRadius = radius }

    fun Activity.text(s: String, sp: Float, color: String = "#111B21") = TextView(this).apply {
        text = s; textSize = sp; setTextColor(Color.parseColor(color))
    }

    fun Activity.icon(s: String, sp: Float = 22f, color: String = "#111B21", click: () -> Unit) = text(s, sp, color).apply {
        gravity = Gravity.CENTER
        minWidth = dp(44); minHeight = dp(44)
        setOnClickListener { click() }
    }

    fun Activity.img(res: Int, size: Int = 46, color: String = "#111B21", click: (() -> Unit)? = null) = ImageView(this).apply {
        setImageResource(res); setColorFilter(Color.parseColor(color))
        scaleType = ImageView.ScaleType.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        if (click != null) setOnClickListener { click() }
    }

    fun Activity.avatar(name: String, size: Int): View = text(name.trim().take(1).uppercase(), size / 2.4f, "#FFFFFF").apply {
        gravity = Gravity.CENTER
        val colors = arrayOf("#128C7E", "#7E57C2", "#D84315", "#1565C0", "#AD1457", "#455A64")
        background = round(colors[(name.hashCode() and 0x7FFFFFFF) % colors.size], dp(size).toFloat())
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    @Suppress("DEPRECATION")
    fun lightBars(a: Activity) {
        a.window.statusBarColor = Color.WHITE
        a.window.navigationBarColor = Color.WHITE
        a.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }
}
