package com.alamgir.bmsclearvoice

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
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
    @Volatile private var wifiOn = false
    @Volatile private var btOn = false

    private fun prefs(c: Context) = c.getSharedPreferences("bms_messages", Context.MODE_PRIVATE)

    @Synchronized
    fun history(c: Context, peer: String): List<String> {
        val a = JSONArray(prefs(c).getString(peer, "[]"))
        return (0 until a.length()).map { a.getString(it) }
    }

    fun peers(c: Context): List<String> = prefs(c).all.keys.sorted()

    @Synchronized
    private fun save(c: Context, peer: String, line: String) {
        val all = (history(c, peer) + line).takeLast(200)
        prefs(c).edit().putString(peer, JSONArray(all).toString()).apply()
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
                                try { s.use { s.soTimeout = 8000; receive(c, s.getInputStream(), s.getOutputStream(), null) } }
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
        val text = inp.readUTF()
        val peer = btName ?: name
        save(c, peer, "$peer: $text")
        o.write(1); o.flush()
        notify(c, peer, text)
    }

    private fun exchange(i: InputStream, o: OutputStream, text: String): Boolean {
        val out = DataOutputStream(o)
        out.writeUTF(WifiDiscovery.deviceName())
        out.writeUTF(text)
        out.flush()
        return i.read() == 1
    }

    /** Blocking. address = IP for Wi-Fi, MAC for Bluetooth. Saved only as sent when the other phone confirms. */
    @SuppressLint("MissingPermission")
    fun send(c: Context, bt: Boolean, address: String, peer: String, text: String): Boolean {
        val ok = try {
            if (bt) {
                val ad = (c.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
                ad.getRemoteDevice(address).createInsecureRfcommSocketToServiceRecord(BT_UUID).use {
                    it.connect()
                    exchange(it.inputStream, it.outputStream, text)
                }
            } else {
                Socket().use {
                    it.connect(InetSocketAddress(address, PORT), 5000)
                    it.soTimeout = 8000
                    exchange(it.getInputStream(), it.getOutputStream(), text)
                }
            }
        } catch (_: Exception) { false }
        if (ok) save(c, peer, "Me: $text")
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
