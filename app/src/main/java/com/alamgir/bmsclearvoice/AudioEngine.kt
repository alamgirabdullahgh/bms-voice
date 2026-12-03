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
import android.media.audiofx.LoudnessEnhancer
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
        var le: LoudnessEnhancer? = null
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

            // Push the system music volume to max, then add extra gain on top of it
            try { am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0) } catch (_: Exception) {}
            try { le = LoudnessEnhancer(track.audioSessionId).also { it.enabled = true } } catch (_: Exception) {}
            var leGainMb = Int.MIN_VALUE

            val inBuf = ShortArray(FRAME)
            val outBuf = ShortArray(FRAME)
            // 4-frame (40 ms) lookahead queue so speech onset is kept even though the gate
            // needs a few frames of proof before it opens (stops clicks/pops from opening it)
            val LA = 4
            val queue = Array(LA) { FloatArray(FRAME) }
            var qFilled = 0
            var cur = FloatArray(FRAME)
            var aboveCount = 0
            var closedFrames = 0
            var paused = false
            var lockout = 0
            var openFrames = 0
            var winMin = 1f; var winMax = 0f; var winN = 0
            var fbPenalty = 1f   // grows each time feedback is caught, makes the gate harder to open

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
                // Bluetooth: speaker is next to the phone, so be much stricter. Zero background sound.
                else openTh = max(openTh * 1.6f, 0.10f - 0.0008f * Settings.sensitivity)   // close-talk: far/echo sound is too quiet to open the gate
                openTh *= fbPenalty
                val closeTh = openTh * (if (mode == OutputMode.BLUETOOTH) 0.75f else 0.6f)

                // need 3 loud frames in a row (30 ms) to open: ignores clicks, pops, bursts
                if (rms > openTh) aboveCount++ else aboveCount = 0
                val holdMax = if (mode == OutputMode.BLUETOOTH) 15 else HOLD_FRAMES
                if (lockout > 0) { lockout--; open = false; hold = 0; aboveCount = 0 }
                else if (aboveCount >= 3) { open = true; hold = holdMax }
                else if (rms < closeTh) { if (hold > 0) hold--; if (hold == 0) open = false }

                // steady-level guard: speech varies a lot, speaker->mic feedback / hiss does not.
                // If the gate stays open >3 s with an almost constant level, force it shut for 2 s.
                if (mode != OutputMode.BLUETOOTH) {
                    // phone speaker: mouth is next to the speaker by design, no feedback lockout/penalty
                    lockout = 0; fbPenalty = 1f
                } else if (open) {
                    openFrames++
                    if (rms < winMin) winMin = rms
                    if (rms > winMax) winMax = rms
                    winN++
                    val steady = winMax < winMin * 2.2f + 0.002f
                    // loud + steady for 1 s  => speaker->mic howl; quieter steady for 3 s => hiss/hum
                    if ((winN >= 100 && winMin > 0.015f && steady) || (winN >= 300 && steady)) {
                        lockout = 300; fbPenalty = minOf(4f, fbPenalty * 1.6f)
                        winMin = 1f; winMax = 0f; winN = 0
                    } else if (winN >= 300) { winMin = 1f; winMax = 0f; winN = 0 }
                } else {
                    openFrames = 0; winMin = 1f; winMax = 0f; winN = 0
                    fbPenalty = maxOf(1f, fbPenalty - 0.0005f)
                }
                gateOpen = open

                // Output the oldest queued frame (4-frame lookahead so speech onset is not clipped)
                if (qFilled == LA) {
                    val oldest = queue[0]
                    val target = if (open) 1f else 0f
                    val vReq = Settings.volume / 100f
                    // up to 150% is applied digitally (soft-clipped); anything above goes to the
                    // LoudnessEnhancer, which boosts beyond the phone's own volume limit
                    val vDig = minOf(vReq, 1.5f)
                    val gMb = if (vReq > 1.5f) (2000f * kotlin.math.log10(vReq / 1.5f)).toInt() else 0
                    if (gMb != leGainMb) { leGainMb = gMb; try { le?.setTargetGain(gMb) } catch (_: Exception) {} }
                    val vol = vDig / sqrt(fbPenalty)
                    // after the gate has been shut ~1.5 s, stop the stream completely so the
                    // Bluetooth speaker gets no signal at all (no hiss / idle noise)
                    if (open) closedFrames = 0 else if (gain <= 0f) closedFrames++
                    if (mode == OutputMode.BLUETOOTH && !open && closedFrames > 150) {
                        if (!paused) { try { track.pause(); track.flush() } catch (_: Exception) {}; paused = true }
                    } else {
                        if (paused) { try { track.play() } catch (_: Exception) {}; paused = false }
                        for (i in 0 until FRAME) {
                            gain = if (gain < target) minOf(target, gain + atk) else maxOf(target, gain - rel)
                            var v = oldest[i] * gain * vol
                            val a = abs(v)
                            if (a > 0.8f) v = (if (v < 0) -1f else 1f) * (0.8f + 0.2f * tanh((a - 0.8f) / 0.2f))
                            outBuf[i] = if (gain <= 0f) 0 else (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                        }
                        track.write(outBuf, 0, FRAME)
                    }
                }
                // rotate queue: drop oldest, append current
                val recycled = if (qFilled == LA) queue[0] else null
                if (qFilled == LA) { for (k in 0 until LA - 1) queue[k] = queue[k + 1]; queue[LA - 1] = cur; cur = recycled!! }
                else { queue[qFilled] = cur; qFilled++; cur = FloatArray(FRAME) }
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
            try { le?.release() } catch (_: Exception) {}
        }
    }
}
