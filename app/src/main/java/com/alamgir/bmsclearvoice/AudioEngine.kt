package com.alamgir.bmsclearvoice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tanh

enum class OutputMode { PHONE_SPEAKER, BLUETOOTH }

/** Live settings shared between the UI and the audio thread. */
object Settings {
    @Volatile var sensitivity = 60   // 0..100, higher = opens the gate more easily
    @Volatile var volume = 120       // 0..250 percent
}

fun findBluetoothOutput(am: AudioManager): AudioDeviceInfo? =
    am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            (Build.VERSION.SDK_INT >= 31 &&
                (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
    }

/**
 * Microphone -> noise gate / filter -> speaker.
 * The gate outputs perfect digital silence while you are not speaking.
 */
class AudioEngine(private val context: Context) {

    companion object {
        const val SAMPLE_RATE = 48000
        const val FRAME = 480            // 10 ms
        private const val HOLD_FRAMES = 25   // keep gate open 250 ms after speech
    }

    @Volatile var running = false
    @Volatile var level = 0f
    @Volatile var gateOpen = false
    private var thread: Thread? = null

    fun start(mode: OutputMode, outputId: Int, onError: (String) -> Unit) {
        if (running) return
        running = true
        thread = Thread({ loop(mode, outputId, onError) }, "bms-audio").also {
            it.priority = Thread.MAX_PRIORITY
            it.start()
        }
    }

    fun stop() {
        running = false
        try { thread?.join(1500) } catch (_: InterruptedException) {}
        thread = null
    }

    private fun loop(mode: OutputMode, outputId: Int, onError: (String) -> Unit) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        var rec: AudioRecord? = null
        var track: AudioTrack? = null
        var ns: NoiseSuppressor? = null
        var aec: AcousticEchoCanceler? = null
        try {
            val source = if (mode == OutputMode.PHONE_SPEAKER)
                MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC
            val minRec = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            rec = AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, max(minRec, FRAME * 2 * 6))
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                onError("Cannot open the microphone"); return
            }
            // Always use the phone's own mic (never the Bluetooth speaker's mic)
            am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                ?.let { rec.setPreferredDevice(it) }
            if (NoiseSuppressor.isAvailable())
                ns = NoiseSuppressor.create(rec.audioSessionId)?.also { it.enabled = true }
            if (mode == OutputMode.PHONE_SPEAKER && AcousticEchoCanceler.isAvailable())
                aec = AcousticEchoCanceler.create(rec.audioSessionId)?.also { it.enabled = true }

            val minTrk = AudioTrack.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(max(minTrk, FRAME * 2 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()

            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val target: AudioDeviceInfo? = if (mode == OutputMode.PHONE_SPEAKER)
                outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            else outputs.firstOrNull { it.id == outputId } ?: findBluetoothOutput(am)
            if (mode == OutputMode.BLUETOOTH && target == null) {
                onError("No Bluetooth speaker connected"); return
            }
            target?.let { track.setPreferredDevice(it) }

            val inBuf = ShortArray(FRAME)
            val outBuf = ShortArray(FRAME)
            var prev = FloatArray(FRAME)
            var cur = FloatArray(FRAME)
            var havePrev = false

            var hpX = 0f; var hpY = 0f
            val hpA = 0.985f                       // ~110 Hz high-pass (removes rumble/wind)
            var noiseFloor = 0.005f
            var hold = 0
            var open = false
            var gain = 0f
            val atk = 1f / (0.004f * SAMPLE_RATE)  // 4 ms attack
            val rel = 1f / (0.10f * SAMPLE_RATE)   // 100 ms release

            rec.startRecording()
            track.play()

            while (running) {
                val n = rec.read(inBuf, 0, FRAME)
                if (n < 0) { onError("Microphone error ($n)"); break }
                if (n == 0) continue
                for (i in n until FRAME) inBuf[i] = 0

                var sum = 0f
                for (i in 0 until FRAME) {
                    val x = inBuf[i] / 32768f
                    val y = hpA * (hpY + x - hpX)
                    hpX = x; hpY = y
                    cur[i] = y
                    sum += y * y
                }
                val rms = sqrt(sum / FRAME)
                level = level * 0.6f + rms * 0.4f

                // adaptive noise floor: drops fast, rises very slowly
                noiseFloor = if (rms < noiseFloor) noiseFloor * 0.8f + rms * 0.2f
                else noiseFloor + (rms - noiseFloor) * 0.0008f
                noiseFloor = noiseFloor.coerceIn(0.0005f, 0.04f)

                val s = Settings.sensitivity / 100f
                var openTh = max(noiseFloor * (4.5f - 2.5f * s), 0.03f - 0.026f * s)
                if (mode == OutputMode.PHONE_SPEAKER) openTh *= 1.5f   // extra feedback guard
                val closeTh = openTh * 0.6f

                if (rms > openTh) { open = true; hold = HOLD_FRAMES }
                else if (rms < closeTh) { if (hold > 0) hold--; if (hold == 0) open = false }
                gateOpen = open

                // Output the previous frame (1-frame lookahead so speech onset is not clipped)
                if (havePrev) {
                    val target = if (open) 1f else 0f
                    val vol = Settings.volume / 100f
                    for (i in 0 until FRAME) {
                        gain = if (gain < target) minOf(target, gain + atk) else maxOf(target, gain - rel)
                        var v = prev[i] * gain * vol
                        val a = abs(v)
                        if (a > 0.8f) v = (if (v < 0) -1f else 1f) * (0.8f + 0.2f * tanh((a - 0.8f) / 0.2f))
                        outBuf[i] = (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    }
                    track.write(outBuf, 0, FRAME)
                }
                val t = prev; prev = cur; cur = t
                havePrev = true
            }
        } catch (e: SecurityException) {
            onError("Microphone permission is missing")
        } catch (e: Exception) {
            onError("Audio error: ${e.message}")
        } finally {
            running = false
            gateOpen = false
            level = 0f
            try { rec?.stop() } catch (_: Exception) {}
            try { rec?.release() } catch (_: Exception) {}
            try { track?.stop() } catch (_: Exception) {}
            try { track?.release() } catch (_: Exception) {}
            try { ns?.release() } catch (_: Exception) {}
            try { aec?.release() } catch (_: Exception) {}
        }
    }
}
