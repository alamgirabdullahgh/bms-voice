package com.alamgir.bmsclearvoice

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import java.io.ByteArrayOutputStream

/** Small JPEG pictures (320x240, about 8 per second), light enough for Bluetooth. */
class CallCamera(private val ctx: Context, private val front: Boolean, private val onFrame: (ByteArray) -> Unit) {
    private val thread = HandlerThread("call-cam").also { it.start() }
    private val handler = Handler(thread.looper)
    private var device: CameraDevice? = null
    private var reader: ImageReader? = null
    @Volatile private var running = true
    private var last = 0L

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun start() {
        try {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val want = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == want }
                ?: cm.cameraIdList.firstOrNull() ?: return
            val turn = ((cm.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90) / 90).toByte()
            val r = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2)
            reader = r
            r.setOnImageAvailableListener({ src ->
                try {
                    val img = src.acquireLatestImage() ?: return@setOnImageAvailableListener
                    img.use {
                        val now = System.currentTimeMillis()
                        if (running && now - last >= 125) {
                            last = now
                            val out = ByteArrayOutputStream()
                            out.write(turn.toInt())
                            YuvImage(nv21(it), ImageFormat.NV21, it.width, it.height, null)
                                .compressToJpeg(Rect(0, 0, it.width, it.height), 45, out)
                            onFrame(out.toByteArray())
                        }
                    }
                } catch (_: Exception) {
                }
            }, handler)
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (!running) { d.close(); return }
                    device = d
                    try {
                        d.createCaptureSession(listOf(r.surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) {
                                try {
                                    val req = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                                    req.addTarget(r.surface)
                                    s.setRepeatingRequest(req.build(), null, handler)
                                } catch (_: Exception) {}
                            }
                            override fun onConfigureFailed(s: CameraCaptureSession) {}
                        }, handler)
                    } catch (_: Exception) {}
                }
                override fun onDisconnected(d: CameraDevice) { d.close() }
                override fun onError(d: CameraDevice, error: Int) { d.close() }
            }, handler)
        } catch (_: Exception) {
        }
    }

    private fun nv21(img: Image): ByteArray {
        val w = img.width
        val h = img.height
        val out = ByteArray(w * h * 3 / 2)
        val y = img.planes[0]
        for (row in 0 until h) for (col in 0 until w)
            out[row * w + col] = y.buffer.get(row * y.rowStride + col * y.pixelStride)
        val u = img.planes[1]
        val v = img.planes[2]
        var i = w * h
        for (row in 0 until h / 2) for (col in 0 until w / 2) {
            out[i++] = v.buffer.get(row * v.rowStride + col * v.pixelStride)
            out[i++] = u.buffer.get(row * u.rowStride + col * u.pixelStride)
        }
        return out
    }

    fun stop() {
        running = false
        handler.post {
            try { device?.close() } catch (_: Exception) {}
            try { reader?.close() } catch (_: Exception) {}
            thread.quitSafely()
        }
    }
}
