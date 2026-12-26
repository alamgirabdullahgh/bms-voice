package com.alamgir.bmsclearvoice

import android.annotation.SuppressLint
import android.bluetooth.BluetoothSocket
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

interface TransportEvents {
    fun onIncoming(who: String)     // we are the one waiting: someone is calling us
    fun onAccepted()                // we are the caller: the other side answered
    fun onHangup(reason: String)    // call ended / declined / link lost
    fun onText(text: String)
    fun onVideo(data: ByteArray)    // rotation(1 byte, x90) + JPEG; empty = camera off
}

/** A link to the other phone. Protocol: HELLO (caller->callee), ACCEPT (answer), HANGUP, AUDIO frames. */
abstract class CallTransport(protected val ev: TransportEvents) {
    companion object {
        const val T_HELLO = 1
        const val T_ACCEPT = 2
        const val T_HANGUP = 3
        const val T_AUDIO = 4
        const val T_TEXT = 5
        const val T_VIDEO = 6
        const val MAX_VIDEO = 60000
        const val FRAME_BYTES = CallEngine.FRAME_BYTES
    }

    private val rx = LinkedBlockingQueue<ByteArray>()
    @Volatile var ended = false
    @Volatile protected var lastRx = System.currentTimeMillis()

    abstract fun sendAudio(frame: ByteArray): Boolean
    abstract fun sendControl(type: Int)
    abstract fun answer()
    abstract fun close()
    protected abstract fun sendData(type: Int, data: ByteArray): Boolean

    private var textId = (System.currentTimeMillis() and 0xFFFFFF).toInt()
    private val seen = HashSet<Int>()

    /** UDP may lose a packet, so a message goes several times with one id; the receiver keeps one. */
    fun sendText(text: String, copies: Int): Boolean {
        val id = ++textId
        val body = text.toByteArray(Charsets.UTF_8)
        val b = java.nio.ByteBuffer.allocate(4 + body.size).putInt(id).put(body).array()
        var ok = false
        for (i in 0 until copies) {
            ok = sendData(T_TEXT, b) || ok
            if (i < copies - 1) try { Thread.sleep(60) } catch (_: InterruptedException) {}
        }
        return ok
    }

    fun sendVideo(data: ByteArray) { if (data.size <= MAX_VIDEO) sendData(T_VIDEO, data) }

    protected fun gotText(b: ByteArray) {
        if (b.size < 4) return
        if (seen.add(java.nio.ByteBuffer.wrap(b).int)) ev.onText(String(b, 4, b.size - 4, Charsets.UTF_8))
    }

    fun nextAudio(): ByteArray? = rx.poll(60, TimeUnit.MILLISECONDS)

    protected fun pushRx(f: ByteArray) {
        rx.offer(f)
        // too far behind (> 240 ms): drop the old frames so the voice does not lag
        if (rx.size > 12) { while (rx.size > 3) rx.poll() }
    }

    protected fun finish(reason: String) {
        synchronized(this) { if (ended) return; ended = true }
        ev.onHangup(reason)
    }
}

/** Wi-Fi: UDP on the local network (same Wi-Fi, or one phone's hotspot). */
class UdpTransport(ev: TransportEvents, private val host: Boolean, private val target: InetSocketAddress?) : CallTransport(ev) {
    @Volatile private var sock: DatagramSocket? = null
    @Volatile private var peer: SocketAddress? = target
    @Volatile private var connected = false

    fun start() { Thread({ loop() }, "udp-call").also { it.isDaemon = true }.start() }

    private fun raw(type: Int, data: ByteArray? = null) {
        val s = sock ?: return
        val to = peer ?: return
        val n = data?.size ?: 0
        val out = ByteArray(1 + n)
        out[0] = type.toByte()
        if (data != null) System.arraycopy(data, 0, out, 1, n)
        s.send(DatagramPacket(out, out.size, to))
    }

    override fun sendAudio(frame: ByteArray): Boolean {
        if (!connected) return true
        return try { raw(T_AUDIO, frame); true } catch (e: Exception) { false }
    }

    override fun sendControl(type: Int) { try { raw(type) } catch (_: Exception) {} }

    override fun sendData(type: Int, data: ByteArray): Boolean =
        connected && try { raw(type, data); true } catch (_: Exception) { false }

    override fun answer() {
        connected = true
        lastRx = System.currentTimeMillis()
        try { raw(T_ACCEPT) } catch (_: Exception) {}
    }

    override fun close() {
        ended = true
        try { sock?.close() } catch (_: Exception) {}
    }

    private fun loop() {
        try {
            val s = if (host) DatagramSocket(null as SocketAddress?).also { it.reuseAddress = true; it.bind(InetSocketAddress(WifiDiscovery.PORT)) }
            else DatagramSocket()
            s.soTimeout = 200
            sock = s
            val buf = ByteArray(65536)
            var lastHello = 0L
            val t0 = System.currentTimeMillis()
            while (!ended) {
                val now = System.currentTimeMillis()
                if (!host && !connected) {
                    if (now - lastHello > 400) { try { raw(T_HELLO) } catch (_: Exception) {}; lastHello = now }
                    if (now - t0 > 45000) { finish("No answer"); break }
                }
                if (connected && now - lastRx > 6000) { finish("Connection lost"); break }
                val p = DatagramPacket(buf, buf.size)
                try { s.receive(p) } catch (e: SocketTimeoutException) { continue }
                if (p.length < 1) continue
                val type = buf[0].toInt()
                if (host) {
                    if (type == T_HELLO) {
                        if (peer == null) { peer = p.socketAddress; ev.onIncoming(p.address.hostAddress ?: "") }
                        continue
                    }
                    if (p.socketAddress != peer) continue
                } else {
                    if (p.address != target?.address) continue
                    if (type == T_ACCEPT) {
                        if (!connected) { connected = true; lastRx = System.currentTimeMillis(); ev.onAccepted() }
                        continue
                    }
                }
                lastRx = System.currentTimeMillis()
                when (type) {
                    T_AUDIO -> if (p.length == 1 + FRAME_BYTES) pushRx(buf.copyOfRange(1, p.length))
                    T_HANGUP -> finish("The other side ended the call")
                    T_TEXT -> if (connected) gotText(buf.copyOfRange(1, p.length))
                    T_VIDEO -> if (connected) ev.onVideo(buf.copyOfRange(1, p.length))
                }
            }
        } catch (e: Exception) {
            if (!ended) finish("Wi-Fi error: ${e.message}")
        } finally {
            try { sock?.close() } catch (_: Exception) {}
        }
    }
}

/** Bluetooth: a classic RFCOMM socket between two paired phones. Messages: type(1) + length(2) + payload. */
class BtTransport(ev: TransportEvents, private val bt: BluetoothSocket, private val incoming: Boolean) : CallTransport(ev) {
    private val out: OutputStream = bt.outputStream
    private val inp = DataInputStream(bt.inputStream)
    private val lock = Any()
    @Volatile private var connected = false

    fun start() { Thread({ readLoop() }, "bt-call-rx").also { it.isDaemon = true }.start() }

    @SuppressLint("MissingPermission")
    private fun readLoop() {
        try {
            if (incoming) {
                val who = try { bt.remoteDevice.name ?: bt.remoteDevice.address } catch (_: Exception) { "Phone" }
                ev.onIncoming(who)
            }
            while (!ended) {
                val type = inp.read()
                val hi = inp.read()
                val lo = inp.read()
                if (type < 0 || hi < 0 || lo < 0) { finish("Bluetooth link lost"); return }
                val len = (hi shl 8) or lo
                val data = ByteArray(len)
                if (len > 0) inp.readFully(data)
                lastRx = System.currentTimeMillis()
                when (type) {
                    T_AUDIO -> if (len == FRAME_BYTES) pushRx(data)
                    T_TEXT -> if (connected) gotText(data)
                    T_VIDEO -> if (connected) ev.onVideo(data)
                    T_ACCEPT -> if (!connected) { connected = true; ev.onAccepted() }
                    T_HANGUP -> { finish("The other side ended the call"); return }
                }
            }
        } catch (e: Exception) {
            if (!ended) finish("Bluetooth link lost")
        }
    }

    private fun write(type: Int, data: ByteArray?): Boolean {
        val n = data?.size ?: 0
        val b = ByteArray(3 + n)
        b[0] = type.toByte()
        b[1] = ((n shr 8) and 0xFF).toByte()
        b[2] = (n and 0xFF).toByte()
        if (data != null) System.arraycopy(data, 0, b, 3, n)
        return try {
            synchronized(lock) { out.write(b); out.flush() }
            true
        } catch (e: IOException) {
            finish("Bluetooth link lost")
            false
        }
    }

    override fun sendAudio(frame: ByteArray): Boolean = if (!connected) true else write(T_AUDIO, frame)
    override fun sendControl(type: Int) { write(type, null) }
    override fun sendData(type: Int, data: ByteArray): Boolean = connected && write(type, data)
    override fun answer() { connected = true; write(T_ACCEPT, null) }
    override fun close() {
        ended = true
        try { bt.close() } catch (_: Exception) {}
    }
}

/** Finding phones on the same Wi-Fi: a waiting phone answers a broadcast "BMS?" with its name. */
object WifiDiscovery {
    const val PORT = 47801
    const val DISC_PORT = 47802

    fun deviceName(): String = try {
        android.os.Build.MODEL ?: "Phone"
    } catch (_: Exception) { "Phone" }

    fun localIps(): List<String> {
        val pref = ArrayList<String>()
        val all = ArrayList<String>()
        try {
            for (ni in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in Collections.list(ni.inetAddresses)) {
                    if (a !is Inet4Address || a.isLoopbackAddress) continue
                    val h = a.hostAddress ?: continue
                    all.add(h)
                    val n = ni.name.lowercase()
                    if (n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap") ||
                        n.startsWith("p2p") || n.startsWith("eth")) pref.add(h)
                }
            }
        } catch (_: Exception) {}
        return if (pref.isNotEmpty()) pref else all
    }

    class Responder {
        @Volatile private var run = false
        private var s: DatagramSocket? = null

        fun start() {
            run = true
            Thread({
                try {
                    val sock = DatagramSocket(null as SocketAddress?)
                    sock.reuseAddress = true
                    sock.broadcast = true
                    sock.bind(InetSocketAddress(DISC_PORT))
                    s = sock
                    val buf = ByteArray(256)
                    while (run) {
                        val p = DatagramPacket(buf, buf.size)
                        sock.receive(p)
                        val msg = String(p.data, 0, p.length, Charsets.UTF_8)
                        if (msg == "BMS?") {
                            val reply = ("BMS!" + deviceName()).toByteArray(Charsets.UTF_8)
                            sock.send(DatagramPacket(reply, reply.size, p.socketAddress))
                        }
                    }
                } catch (_: Exception) {
                }
            }, "bms-disc").also { it.isDaemon = true }.start()
        }

        fun stop() {
            run = false
            try { s?.close() } catch (_: Exception) {}
        }
    }

    /** Returns (ip, name) of waiting BMS phones on this network. */
    fun find(timeoutMs: Int = 1600): List<Pair<String, String>> {
        val found = LinkedHashMap<String, String>()
        var sock: DatagramSocket? = null
        try {
            val sk = DatagramSocket()
            sk.broadcast = true
            sk.soTimeout = 300
            sock = sk
            val probe = "BMS?".toByteArray(Charsets.UTF_8)
            val targets = ArrayList<InetAddress>()
            targets.add(InetAddress.getByName("255.255.255.255"))
            for (ni in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) { val b = ia.broadcast; if (b != null) targets.add(b) }
            }
            val end = System.currentTimeMillis() + timeoutMs
            var lastSend = 0L
            val buf = ByteArray(256)
            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() - lastSend > 500) {
                    for (t in targets) { try { sk.send(DatagramPacket(probe, probe.size, t, DISC_PORT)) } catch (_: Exception) {} }
                    lastSend = System.currentTimeMillis()
                }
                try {
                    val p = DatagramPacket(buf, buf.size)
                    sk.receive(p)
                    val m = String(p.data, 0, p.length, Charsets.UTF_8)
                    if (m.startsWith("BMS!")) found[p.address.hostAddress ?: ""] = m.substring(4)
                } catch (_: SocketTimeoutException) {
                }
            }
        } catch (_: Exception) {
        } finally {
            try { sock?.close() } catch (_: Exception) {}
        }
        val mine = localIps().toSet()
        return found.filterKeys { it.isNotEmpty() && it !in mine }.map { it.key to it.value }
    }
}
