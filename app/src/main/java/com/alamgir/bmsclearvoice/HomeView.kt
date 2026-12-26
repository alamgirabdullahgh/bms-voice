package com.alamgir.bmsclearvoice

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.alamgir.bmsclearvoice.Ui.avatar
import com.alamgir.bmsclearvoice.Ui.dp
import com.alamgir.bmsclearvoice.Ui.img
import com.alamgir.bmsclearvoice.Ui.text

/** Home: chat list with search, and bottom tabs Chats / Calls / Files / Tools. */
class HomeView(private val a: Activity, private val openMenu: () -> Unit, private val shareApp: () -> Unit) {
    private val h = Handler(Looper.getMainLooper())
    private var tab = 0
    private var peers: List<Messages.Peer> = emptyList()
    private var searching = false
    private var shown = ""
    private val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val menu = a.img(R.drawable.ic_menu) { openMenu() }
    private val netLine = a.text("", 12f, Ui.GREY).apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(6)); setOnClickListener { Net.check(a) } }
    private var netAt = 0L
    private val search = EditText(a).apply {
        hint = "Search..."; setSingleLine(); textSize = 16f
        setTextColor(Color.BLACK); setHintTextColor(Color.parseColor(Ui.GREY))
        background = Ui.round("#F5F5F5", a.dp(28).toFloat())
        setPadding(a.dp(20), a.dp(12), a.dp(20), a.dp(12))
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { render() }
            override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
        })
    }
    private val tabs = LinearLayout(a)
    val view: View

    init {
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        val top = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(6), a.dp(8), a.dp(6), a.dp(8)) }
        top.addView(menu)
        top.addView(a.text("BMS", 24f).apply { setTypeface(null, Typeface.BOLD); setPadding(a.dp(8), 0, 0, 0) },
            LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(a.icon("📷", 20f) { toast("Open a chat, then tap the photo button") })
        top.addView(a.icon("⋮", 24f) { openMenu() })
        col.addView(top)
        col.addView(search, LinearLayout.LayoutParams(-1, -2).apply { setMargins(a.dp(12), 0, a.dp(12), a.dp(8)) })
        val body = FrameLayout(a)
        body.addView(ScrollView(a).apply { addView(list) })
        body.addView(a.icon("＋", 26f, "#FFFFFF") { find() }.apply { background = Ui.round("#111B21", a.dp(16).toFloat()) },
            FrameLayout.LayoutParams(a.dp(56), a.dp(56), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, a.dp(16), a.dp(16)) })
        col.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(tabs)
        view = col
        drawTabs()
        render()
    }

    private fun toast(s: String) = Toast.makeText(a, s, Toast.LENGTH_LONG).show()

    private fun drawTabs() {
        tabs.removeAllViews()
        listOf("💬" to "Chats", "📞" to "Calls", "📁" to "Files", "🛠" to "Tools").forEachIndexed { i, (ic, name) ->
            val c = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(0, a.dp(8), 0, a.dp(8))
                setOnClickListener { tab = i; drawTabs(); render() }
            }
            c.addView(a.text(ic, 20f).apply {
                gravity = Gravity.CENTER
                if (i == tab) background = Ui.round("#E7F5E9", a.dp(18).toFloat())
            }, LinearLayout.LayoutParams(a.dp(60), a.dp(32)))
            c.addView(a.text(name, 13f).apply { if (i == tab) setTypeface(null, Typeface.BOLD) })
            tabs.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    fun find() {
        if (searching) return
        searching = true; shown = ""; render()
        Thread {
            val p = Messages.discover(a.applicationContext)
            h.post { peers = p; searching = false; shown = ""; render() }
        }.start()
    }

    /** Called a few times a second by the activity. */
    fun tick(updateAvailable: Boolean) {
        menu.text = if (updateAvailable) "☰•" else "☰"
        render()
    }

    private fun open(p: Messages.Peer) {
        a.startActivity(Intent(a, MessageActivity::class.java)
            .putExtra("peer", p.name).putExtra("bt", p.bt).putExtra("address", p.address))
    }

    private fun row(name: String, sub: String, time: String, click: () -> Unit) {
        val r = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(12), a.dp(10), a.dp(14), a.dp(10))
            setOnClickListener { click() }
        }
        r.addView(a.avatar(name, 50))
        val mid = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(12), 0, a.dp(8), 0) }
        for ((s, sp, color) in listOf(Triple(name, 17f, "#111B21"), Triple(sub, 14f, Ui.GREY)))
            mid.addView(a.text(s, sp, color).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        r.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(a.text(time, 12f, Ui.GREY))
        list.addView(r)
    }

    private fun note(s: String) = list.addView(a.text(s, 14f, Ui.GREY).apply { setPadding(a.dp(20), a.dp(24), a.dp(20), 0) })

    private fun render() {
        val q = search.text.toString().trim()
        val names = (Messages.peers(a) + peers.map { it.name }).distinct().filter { it.contains(q, true) }
        val chats = names.map { it to Messages.history(a, it) }.sortedByDescending { it.second.lastOrNull()?.time ?: 0L }
        val key = "$tab|$q|$searching|" + peers.joinToString { it.name + it.address } +
            chats.joinToString { it.first + it.second.size + it.second.lastOrNull()?.time }
        if (key == shown) return
        shown = key
        list.removeAllViews()
        when (tab) {
            0 -> {
                if (searching) note("Searching for phones…")
                for ((name, items) in chats) {
                    val last = items.lastOrNull()
                    val near = peers.firstOrNull { it.name == name }
                    val sub = if (last == null) "Nearby · tap to chat" else (if (last.me) "✓✓ " else "") + last.text
                    row(name, sub, Messages.clock(last?.time ?: 0L)) { open(near ?: Messages.Peer(name, false, null)) }
                }
                if (chats.isEmpty() && !searching) note("No chats yet. Use the same Wi-Fi/hotspot or pair by Bluetooth, then tap ＋.")
            }
            1 -> {
                row("Wi-Fi Call", "Same Wi-Fi or hotspot", "") { a.startActivity(Intent(a, CallActivity::class.java).putExtra("link", "wifi")) }
                row("Bluetooth Call", "Nearby phone", "") { a.startActivity(Intent(a, CallActivity::class.java).putExtra("link", "bt")) }
            }
            2 -> {
                val files = chats.flatMap { (name, items) -> items.filter { it.uri != null }.map { name to it } }.sortedByDescending { it.second.time }
                for ((name, f) in files) row(f.text, "From $name", Messages.clock(f.time)) { openFile(a, Uri.parse(f.uri), f.mime) }
                if (files.isEmpty()) note("Received files will show here.")
            }
            else -> {
                row("Share BMS", "Give this app to another phone", "") { shareApp() }
                row("Mic to speaker & settings", "Volume, sensitivity, update", "") { openMenu() }
            }
        }
    }

    companion object {
        fun openFile(a: Activity, uri: Uri, mime: String) {
            try {
                a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (_: Exception) {
                Toast.makeText(a, "No app can open this file. Look in Downloads/BMS.", Toast.LENGTH_LONG).show()
            }
        }
    }
}
