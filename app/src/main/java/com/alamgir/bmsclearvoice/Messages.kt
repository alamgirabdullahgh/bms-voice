package com.alamgir.bmsclearvoice

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import org.json.JSONArray

/** Text messages, separate from calls: one short connection per message, saved on the phone. */
object Messages {
    private const val PORT = 47803
    private val BT_UUID: UUID = UUID.fromString("7a1e5d3c-2b4f-4c6a-9d8e-0b1c2d3e4f51")
    @Volatile var wifiOn = false
        private set
    @Volatile var btOn = false
        private set
    private val sendLock = Any()

    private fun prefs(c: Context) = c.getSharedPreferences("bms_messages", Context.MODE_PRIVATE)

    class Item(val me: Boolean, val text: String, val uri: String?, val mime: String, val time: Long)
    class Peer(val name: String, val bt: Boolean, val address: String?)

    fun clock(t: Long): String = if (t == 0L) "" else
        java.text.SimpleDateFormat(if (android.text.format.DateUtils.isToday(t)) "h:mm a" else "d MMM", java.util.Locale.US).format(java.util.Date(t))

    /** Blocking: phones answering on Wi-Fi, plus paired Bluetooth devices. */
    @SuppressLint("MissingPermission")
    fun discover(c: Context): List<Peer> {
        val out = ArrayList<Peer>()
        out.add(Peer(SELF, false, SELF_ADDR))
        for ((ip, name) in WifiDiscovery.find()) out.add(Peer(name, false, ip))
        try {
            val ad = (c.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (ad != null && ad.isEnabled) for (d in ad.bondedDevices)
                if (out.none { it.name == d.name }) out.add(Peer(d.name ?: d.address, true, d.address))
        } catch (_: Exception) {}
        return out
    }
    /** what to send: a file, a voice note or an app */
    class Source(val name: String, val mime: String, val size: Long, val open: () -> InputStream)
    @Volatile var status = ""
    /** one-phone test chat: everything goes through the real send/receive code and comes back here */
    const val SELF = "Test (এই ফোন)"
    const val SELF_ADDR = "127.0.0.1"

    private fun raw(c: Context, peer: String) = JSONArray(prefs(c).getString(peer, "[]"))

    @Synchronized
    fun history(c: Context, peer: String): List<Item> {
        val a = raw(c, peer)
        return (0 until a.length()).map {
            val o = a.optJSONObject(it)
            if (o == null) Item(false, a.getString(it), null, "", 0L)
            else Item(o.optBoolean("me"), o.optString("text"), o.optString("uri").ifEmpty { null }, o.optString("mime"), o.optLong("t"))
        }
    }

    fun peers(c: Context): List<String> = prefs(c).all.keys.sorted()

    @Synchronized
    private fun save(c: Context, peer: String, me: Boolean, text: String, uri: String = "", mime: String = "") {
        val a = raw(c, peer)
        a.put(JSONObject().put("me", me).put("text", text).put("uri", uri).put("mime", mime).put("t", System.currentTimeMillis()))
        while (a.length() > 200) a.remove(0)
        prefs(c).edit().putString(peer, a.toString()).apply()
    }

    private fun copy(i: InputStream, o: OutputStream, size: Long, what: String) {
        val buf = ByteArray(16384)
        var done = 0L
        var shown = -1L
        while (done < size) {
            val n = i.read(buf, 0, minOf(buf.size.toLong(), size - done).toInt())
            if (n < 0) throw java.io.EOFException()
            o.write(buf, 0, n)
            done += n
            val pct = done * 100 / size
            if (pct != shown) { shown = pct; status = "$what $pct%" }
        }
    }

    /** Android 10+: Downloads/BMS. Older: the app's own folder, opened through FilesProvider. */
    private fun store(c: Context, name: String, mime: String, i: InputStream, size: Long): Uri {
        val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").takeLast(100).ifBlank { "file" }
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safe)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/BMS")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw java.io.IOException()
            try {
                c.contentResolver.openOutputStream(uri)!!.use { copy(i, it, size, "Receiving") }
                c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                c.contentResolver.delete(uri, null, null)
                throw e
            }
            return uri
        }
        val f = File(FilesProvider.dir(c), "${System.currentTimeMillis()}_$safe")
        try { f.outputStream().use { copy(i, it, size, "Receiving") } }
        catch (e: Exception) { f.delete(); throw e }
        return FilesProvider.uri(f)
    }

    /** Safe to call again and again: starts whichever listener is not running. */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun listen(ctx: Context) {
        val c = ctx.applicationContext
        if (!wifiOn) {
            wifiOn = true
            Thread({
                try {
                    ServerSocket(PORT).use { ss ->
                        while (true) {
                            val s = ss.accept()
                            Thread {
                                try { s.use { s.soTimeout = 30000; receive(c, s.getInputStream(), s.getOutputStream(), null) } }
                                catch (_: Exception) {}
                            }.start()
                        }
                    }
                } catch (_: Exception) {
                } finally { wifiOn = false }
            }, "msg-wifi").also { it.isDaemon = true }.start()
        }
        if (!btOn) {
            val ad = (c.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return
            val ss = try {
                if (!ad.isEnabled) return
                ad.listenUsingInsecureRfcommWithServiceRecord("BMS Message", BT_UUID)
            } catch (_: Exception) { return }   // permission not given yet
            btOn = true
            Thread({
                try {
                    while (true) {
                        val s = ss.accept()
                        Thread {
                            try {
                                val who = s.remoteDevice.name ?: s.remoteDevice.address
                                receive(c, s.inputStream, s.outputStream, who)
                                Thread.sleep(500)   // let the reply reach the sender before closing
                            } catch (_: Exception) {
                            } finally { try { s.close() } catch (_: Exception) {} }
                        }.start()
                    }
                } catch (_: Exception) {
                } finally {
                    try { ss.close() } catch (_: Exception) {}
                    btOn = false
                }
            }, "msg-bt").also { it.isDaemon = true }.start()
        }
    }

    private fun receive(c: Context, i: InputStream, o: OutputStream, btName: String?) {
        val inp = DataInputStream(i)
        val name = inp.readUTF()
        val isFile = inp.readBoolean()
        val text = inp.readUTF()
        val mime = inp.readUTF()
        val size = inp.readLong()
        val peer = btName ?: name
        if (isFile) {
            try { save(c, peer, false, text, store(c, text, mime, inp, size).toString(), mime) }
            finally { status = "" }
        } else save(c, peer, false, text)
        o.write(1); o.flush()
        notify(c, peer, text)
    }

    private fun exchange(i: InputStream, o: OutputStream, text: String, src: Source?, from: String = WifiDiscovery.deviceName()): Boolean {
        val out = DataOutputStream(o)
        out.writeUTF(from)
        out.writeBoolean(src != null)
        out.writeUTF(src?.name ?: text)
        out.writeUTF(src?.mime ?: "text/plain")
        out.writeLong(src?.size ?: 0L)
        if (src != null) src.open().use { copy(it, out, src.size, "Sending") }
        out.flush()
        return i.read() == 1
    }

    /** Blocking. address = IP for Wi-Fi, MAC for Bluetooth. Saved only as sent when the other phone confirms. */
    @SuppressLint("MissingPermission")
    private fun sendOne(c: Context, bt: Boolean, address: String, text: String, src: Source?): Boolean = synchronized(sendLock) { try {
        if (bt) {
            val ad = (c.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            ad.cancelDiscovery()
            ad.getRemoteDevice(address).createInsecureRfcommSocketToServiceRecord(BT_UUID).use {
                it.connect()
                exchange(it.inputStream, it.outputStream, text, src)
            }
        } else {
            Socket().use {
                it.connect(InetSocketAddress(address, PORT), 5000)
                it.soTimeout = 30000
                exchange(it.getInputStream(), it.getOutputStream(), text, src,
                    if (address == SELF_ADDR) SELF else WifiDiscovery.deviceName())
            }
        }
    } catch (_: Exception) { false } }

    fun send(c: Context, bt: Boolean, address: String, peer: String, text: String, src: Source? = null): Boolean {
        val ok = sendOne(c, bt, address, text, src)
        status = ""
        if (ok) save(c, peer, true, src?.name ?: text)
        return ok
    }

    private fun notify(c: Context, peer: String, text: String) {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("bms_msg", "BMS message", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(c, peer.hashCode(),
            Intent(c, MessageActivity::class.java).putExtra("peer", peer),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(peer.hashCode(), Notification.Builder(c, "bms_msg")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(peer).setContentText(text)
            .setContentIntent(open).setAutoCancel(true).build())
    }
}
