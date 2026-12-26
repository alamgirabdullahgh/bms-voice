package com.alamgir.bmsclearvoice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/** Shows whether Wi-Fi / hotspot and Bluetooth are usable on this phone. */
object Net {
    /** address on Wi-Fi or own hotspot; mobile data does not count */
    private fun localIp(): String? = try {
        Collections.list(NetworkInterface.getNetworkInterfaces())
            .filter { n -> n.isUp && listOf("wlan", "ap", "swlan", "softap", "p2p").any { n.name.startsWith(it) } }
            .flatMap { Collections.list(it.inetAddresses) }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
    } catch (_: Exception) { null }

    private fun adapter(c: Context): BluetoothAdapter? = (c.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private fun btOn(c: Context) = try { adapter(c)?.isEnabled == true } catch (_: Exception) { false }

    private fun wifiOn(c: Context) =
        (c.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.isWifiEnabled == true

    fun line(c: Context): String =
        (if (wifiOn(c) || localIp() != null) "🟢 Wi-Fi" else "🔴 Wi-Fi") + "    " +
        (if (btOn(c)) "🟢 Bluetooth" else "🔴 Bluetooth") + "    (চাপলে বিস্তারিত)"

    @SuppressLint("MissingPermission")
    fun check(a: Activity) {
        if (Build.VERSION.SDK_INT >= 31 && a.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT), 79)
            return
        }
        Messages.listen(a)
        val ip = localIp()
        val wifi = (a.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.isWifiEnabled == true
        var phones = "খোঁজা হচ্ছে…"
        val near = HashSet<String>()
        var scan = "খোঁজা হচ্ছে…"
        val paired = try { adapter(a)?.bondedDevices?.size ?: 0 } catch (_: Exception) { 0 }
        fun report() = "Wi-Fi: " + (if (wifi) "চালু" else "বন্ধ") +
            "\nWi-Fi/হটস্পট ঠিকানা: " + (ip ?: "নেই (কলের জন্য দরকার নেই)") +
            "\nWi-Fi-তে BMS ফোন: " + phones +
            "\nWi-Fi মেসেজ নিতে প্রস্তুত: " + (if (Messages.wifiOn) "হ্যাঁ" else "না") +
            "\n\nBluetooth: " + (if (btOn(a)) "চালু" else "বন্ধ") +
            "\nPair করা ডিভাইস: " + paired +
            "\nআশেপাশে পাওয়া Bluetooth ডিভাইস: " + scan +
            "\nBluetooth মেসেজ নিতে প্রস্তুত: " + (if (Messages.btOn) "হ্যাঁ" else "না")
        val dialog = AlertDialog.Builder(a).setTitle("Connection check").setMessage(report()).setPositiveButton("OK", null).create()
        val h = Handler(Looper.getMainLooper())
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                if (d != null) near.add(d.address)
                scan = "${near.size} টি"
                dialog.setMessage(report())
            }
        }
        var open = true
        a.registerReceiver(rx, IntentFilter(BluetoothDevice.ACTION_FOUND))
        val started = try { btOn(a) && adapter(a)?.startDiscovery() == true } catch (_: Exception) { false }
        if (!started) scan = "খোঁজা যায়নি" + if (Build.VERSION.SDK_INT < 31) " (Location অনুমতি ও চালু থাকা লাগতে পারে)" else ""
        dialog.setOnDismissListener {
            open = false
            try { a.unregisterReceiver(rx) } catch (_: Exception) {}
            try { adapter(a)?.cancelDiscovery() } catch (_: Exception) {}
        }
        dialog.setMessage(report())
        dialog.show()
        h.postDelayed({ if (open && started) { scan = "${near.size} টি (খোঁজা শেষ)"; dialog.setMessage(report()) } }, 12000)
        Thread {
            val n = WifiDiscovery.find(3000).size
            h.post { phones = "$n টি"; if (open) dialog.setMessage(report()) }
        }.start()
    }
}
