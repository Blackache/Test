package com.trainer.cueassist

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.min

class OverlayService : Service() {
    private var projection: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var view: OverlayView? = null
    private var wm: WindowManager? = null
    private var thread: HandlerThread? = null
    private var last = 0L
    private var bytes = ByteArray(0)
    private var pixels = IntArray(0)
    private val smoother = Smoother()
    private var realW = 1
    private var realH = 1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == "STOP") {
            stopSelf(); return START_NOT_STICKY
        }
        startFg()
        val code = intent.getIntExtra("code", 0)
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        try {
            begin(code, data)
        } catch (e: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("cue", "CueAssist", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, OverlayService::class.java).setAction("STOP"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        @Suppress("DEPRECATION")
        val n = Notification.Builder(this, "cue")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("CueAssist работает")
            .setContentText("Нажми «Стоп», чтобы выключить оверлей")
            .addAction(android.R.drawable.ic_delete, "Стоп", stop)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    private fun begin(code: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(code, data)
        projection = proj
        val th = HandlerThread("cap"); th.start(); thread = th
        val handler = Handler(th.looper)
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, handler)

        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm!!.defaultDisplay.getRealMetrics(dm)
        val rw = max(dm.widthPixels, dm.heightPixels)
        val rh = min(dm.widthPixels, dm.heightPixels)
        realW = rw; realH = rh
        val cw = max(320, (rw * 2) / 3)
        val ch = max(180, (rh * 2) / 3)

        val v = OverlayView(this)
        view = v
        val lp = WindowManager.LayoutParams(
            rw, rh,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        wm!!.addView(v, lp)

        val rd = ImageReader.newInstance(cw, ch, PixelFormat.RGBA_8888, 2)
        reader = rd
        vd = proj.createVirtualDisplay(
            "cue", cw, ch, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, rd.surface, null, handler
        )
        rd.setOnImageAvailableListener({ r -> onFrame(r, cw, ch) }, handler)
    }

    private fun onFrame(r: ImageReader, w: Int, h: Int) {
        val img = r.acquireLatestImage() ?: return
        try {
            val now = SystemClock.uptimeMillis()
            if (now - last < 33) return
            last = now
            val plane = img.planes[0]
            val bb = plane.buffer
            val rs = plane.rowStride
            val ps = plane.pixelStride
            if (bytes.size != bb.remaining()) bytes = ByteArray(bb.remaining())
            bb.get(bytes)
            if (pixels.size != w * h) pixels = IntArray(w * h)
            for (y in 0 until h) {
                var o = y * rs
                val row = y * w
                for (x in 0 until w) {
                    pixels[row + x] = (0xFF shl 24) or
                            ((bytes[o].toInt() and 255) shl 16) or
                            ((bytes[o + 1].toInt() and 255) shl 8) or
                            (bytes[o + 2].toInt() and 255)
                    o += ps
                }
            }
            val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
            val cux = prefs.getInt("cx", 100) - 100
            val cuy = prefs.getInt("cy", 100) - 100
            val raw = Detector.analyze(pixels, w, h, cux, cuy)
            val scene = smoother.apply(raw)
            val segs = Detector.predict(scene)
            val dbg = prefs.getBoolean("dbg", false)
            view?.post { view?.update(scene, segs, dbg, realW, realH) }
        } finally {
            img.close()
        }
    }

    override fun onDestroy() {
        try { reader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { vd?.release() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { view?.let { wm?.removeView(it) } } catch (_: Exception) {}
        thread?.quitSafely()
        super.onDestroy()
    }
}