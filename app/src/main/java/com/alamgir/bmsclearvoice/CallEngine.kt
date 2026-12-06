package com.alamgir.bmsclearvoice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor

/**
 * A live two-way voice call (both people can talk at the same time, like a SIM call).
 * 16 kHz mono 16-bit, 20 ms frames, microphone with echo cancellation -> transport -> other phone's speaker.
 */
class CallEngine(private val ctx: Context, private val t: CallTransport) {
    companion object {
        const val RATE = 16000
        const val FRAME = 320                 // 20 ms
        const val FRAME_BYTES = FRAME * 2
    }

    @Volatile var running = false
    @Volatile var level = 0f
    @Volatile var muted = false
    private var cap: Thread? = null
    private var play: Thread? = null
    private var am: AudioManager? = null
    private var oldMode = AudioManager.MODE_NORMAL
    private var oldSpeaker = false

    fun start(onEnd: (String) -> Unit) {
        running = true
        val a = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am = a
        oldMode = a.mode
        oldSpeaker = a.isSpeakerphoneOn
        a.mode = AudioManager.MODE_IN_COMMUNICATION
        setSpeaker(CallSession.speaker)
        muted = CallSession.muted
        cap = Thread({ capture(onEnd) }, "call-cap").also { it.start() }
        play = Thread({ playback() }, "call-play").also { it.start() }
    }

    fun setSpeaker(on: Boolean) {
        try { am?.isSpeakerphoneOn = on } catch (_: Exception) {}
    }

    fun stop() {
        running = false
        try { cap?.join(600) } catch (_: InterruptedException) {}
        try { play?.join(600) } catch (_: InterruptedException) {}
        cap = null; play = null
        try {
            am?.mode = oldMode
            am?.isSpeakerphoneOn = oldSpeaker
        } catch (_: Exception) {}
    }

    @SuppressLint("MissingPermission")
    private fun capture(onEnd: (String) -> Unit) {
        var rec: AudioRecord? = null
        var ns: NoiseSuppressor? = null
        var aec: AcousticEchoCanceler? = null
        try {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME_BYTES * 8))
            if (rec.state != AudioRecord.STATE_INITIALIZED) { onEnd("Cannot open the microphone"); return }
            if (AcousticEchoCanceler.isAvailable())
                aec = AcousticEchoCanceler.create(rec.audioSessionId)?.also { it.enabled = true }
            if (NoiseSuppressor.isAvailable())
                ns = NoiseSuppressor.create(rec.audioSessionId)?.also { it.enabled = true }
            rec.startRecording()
            val sh = ShortArray(FRAME)
            val bytes = ByteArray(FRAME_BYTES)
            while (running && !t.ended) {
                var got = 0
                while (got < FRAME && running) {
                    val n = rec.read(sh, got, FRAME - got)
                    if (n < 0) { onEnd("Microphone error"); return }
                    got += n
                }
                if (!running) break
                var sum = 0.0
                val mute = muted
                for (i in 0 until FRAME) {
                    val v = if (mute) 0 else sh[i].toInt()
                    bytes[2 * i] = (v and 0xFF).toByte()
                    bytes[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
                    sum += v.toDouble() * v
                }
                level = Math.sqrt(sum / FRAME).toFloat() / 32768f
                if (!t.sendAudio(bytes)) { if (running && !t.ended) onEnd("Connection lost"); return }
            }
        } catch (e: SecurityException) {
            onEnd("Microphone permission is missing")
        } catch (e: Exception) {
            if (running) onEnd("Audio error: ${e.message}")
        } finally {
            try { rec?.stop() } catch (_: Exception) {}
            try { rec?.release() } catch (_: Exception) {}
            try { ns?.release() } catch (_: Exception) {}
            try { aec?.release() } catch (_: Exception) {}
        }
    }

    private fun playback() {
        var track: AudioTrack? = null
        try {
            val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(min, FRAME_BYTES * 6))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.play()
            while (running && !t.ended) {
                val f = t.nextAudio() ?: continue
                track.write(f, 0, f.size)
            }
        } catch (_: Exception) {
        } finally {
            try { track?.stop() } catch (_: Exception) {}
            try { track?.release() } catch (_: Exception) {}
        }
    }
}
