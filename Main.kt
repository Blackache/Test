package com.cueassist

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// ───────────────────────── Настройки и результат анализа ─────────────────────────

class Cfg(val radPct: Float, val margin: Float, val pocketK: Float, val debug: Boolean)

/** kind: 0 = белый после удара, 1 = шар, который бью */
class Route(val kind: Int, val pts: List<PointF>, val pocket: PointF?)

class Frame(
    val table: RectF,
    val inner: RectF,
    val r: Float,
    val segs: List<FloatArray>,
    val g: PointF?,
    val routes: List<Route>
)

// ───────────────────────── Анализ кадра ─────────────────────────

class Analyzer {
    private var mask = ByteArray(0)
    private var integ = IntArray(0)
    private val rnd = java.util.Random(7)

    fun analyze(px: IntArray, stride: Int, w: Int, h: Int, cfg: Cfg): Frame? {
        val table = findTable(px, stride, w, h) ?: return null
        if (table.width() < 300f || table.height() < 150f) return null

        val r = table.width() * cfg.radPct / 100f
        val m = cfg.margin + r
        val inner = RectF(table.left + m, table.top + m, table.right - m, table.bottom - m)
        if (inner.width() < 100f || inner.height() < 50f) return null

        val segs = findSegments(px, stride, w, h, table, r)
        if (segs.size < 2) return Frame(table, inner, r, segs, null, emptyList())

        // Ищем «главную» линию (белый -> призрачный шар) и точку G у её конца,
        // рядом с которой начинаются короткие линии
        var bestScore = -1f
        var gx = 0f
        var gy = 0f
        var mainIdx = -1
        for (si in segs.indices) {
            val s = segs[si]
            val len = hypot(s[2] - s[0], s[3] - s[1])
            for (e in 0..1) {
                val ex = s[e * 2]
                val ey = s[e * 2 + 1]
                var c = 0
                for (oi in segs.indices) {
                    if (oi == si) continue
                    val o = segs[oi]
                    val d = min(hypot(o[0] - ex, o[1] - ey), hypot(o[2] - ex, o[3] - ey))
                    if (d < 3.5f * r) c++
                }
                val sc = c * 10000f + len
                if (c > 0 && sc > bestScore) {
                    bestScore = sc; gx = ex; gy = ey; mainIdx = si
                }
            }
        }
        if (mainIdx < 0) return Frame(table, inner, r, segs, null, emptyList())

        // короткие линии
        class Cand(val nearD: Float, val fx: Float, val fy: Float, val dx: Float, val dy: Float)
        val cands = ArrayList<Cand>()
        for (oi in segs.indices) {
            if (oi == mainIdx) continue
            val o = segs[oi]
            val d0 = hypot(o[0] - gx, o[1] - gy)
            val d1 = hypot(o[2] - gx, o[3] - gy)
            val nearD = min(d0, d1)
            if (nearD > 3.5f * r) continue
            val nx: Float
            val ny: Float
            val fx: Float
            val fy: Float
            if (d0 <= d1) {
                nx = o[0]; ny = o[1]; fx = o[2]; fy = o[3]
            } else {
                nx = o[2]; ny = o[3]; fx = o[0]; fy = o[1]
            }
            val len = hypot(fx - nx, fy - ny)
            if (len < 1f) continue
            cands.add(Cand(nearD, fx, fy, (fx - nx) / len, (fy - ny) / len))
        }
        cands.sortBy { it.nearD }

        val routes = ArrayList<Route>()
        for ((i, c) in cands.withIndex()) {
            if (i >= 3) break
            val kind = if (cands.size >= 2 && i == 0) 0 else 1
            routes.add(trace(kind, c.fx, c.fy, c.dx, c.dy, inner, r, cfg.pocketK))
        }
        return Frame(table, inner, r, segs, PointF(gx, gy), routes)
    }

    // ── поиск стола по цвету сукна ──
    private fun findTable(px: IntArray, stride: Int, w: Int, h: Int): RectF? {
        val st = 4
        val cols = IntArray(w / st + 1)
        val rows = IntArray(h / st + 1)
        var y = 0
        while (y < h) {
            val base = y * stride
            var x = 0
            while (x < w) {
                val c = px[base + x]
                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                if (b > 140 && g > 110 && b > r + 50 && g > r + 20) {
                    cols[x / st]++
                    rows[y / st]++
                }
                x += st
            }
            y += st
        }
        val mr = rows.max()
        val mc = cols.max()
        if (mr < 50 || mc < 30) return null
        var y1 = -1
        var y2 = -1
        for (i in rows.indices) if (rows[i] >= mr * 0.5f) {
            if (y1 < 0) y1 = i
            y2 = i
        }
        var x1 = -1
        var x2 = -1
        for (i in cols.indices) if (cols[i] >= mc * 0.5f) {
            if (x1 < 0) x1 = i
            x2 = i
        }
        if (x1 < 0 || y1 < 0) return null
        return RectF((x1 * st).toFloat(), (y1 * st).toFloat(), (x2 * st + st).toFloat(), (y2 * st + st).toFloat())
    }

    // ── поиск белых тонких линий ──
    private fun findSegments(px: IntArray, stride: Int, w: Int, h: Int, table: RectF, r: Float): List<FloatArray> {
        val x0 = max(0, table.left.toInt())
        val y0 = max(0, table.top.toInt())
        val x1 = min(w - 1, table.right.toInt())
        val y1 = min(h - 1, table.bottom.toInt())
        val mw = x1 - x0 + 1
        val mh = y1 - y0 + 1
        if (mw < 50 || mh < 50) return emptyList()

        if (mask.size < mw * mh) mask = ByteArray(mw * mh) else java.util.Arrays.fill(mask, 0, mw * mh, 0.toByte())
        val iw = mw + 1
        if (integ.size < iw * (mh + 1)) integ = IntArray(iw * (mh + 1))
        for (i in 0 until iw) integ[i] = 0
        for (y in 0 until mh) {
            var rowSum = 0
            integ[(y + 1) * iw] = 0
            val base = (y0 + y) * stride + x0
            for (x in 0 until mw) {
                val c = px[base + x]
                val white = ((c shr 16) and 255) > 228 && ((c shr 8) and 255) > 228 && (c and 255) > 228
                if (white) {
                    mask[y * mw + x] = 1
                    rowSum++
                }
                integ[(y + 1) * iw + x + 1] = integ[y * iw + x + 1] + rowSum
            }
        }

        // убираем «толстые» белые пятна (биток, блики, цифры на шарах): всё, где помещается квадрат 9x9
        var centers = 0
        for (y in 4 until mh - 4) {
            for (x in 4 until mw - 4) {
                val sum = integ[(y + 5) * iw + x + 5] - integ[(y - 4) * iw + x + 5] -
                        integ[(y + 5) * iw + x - 4] + integ[(y - 4) * iw + x - 4]
                if (sum == 81) {
                    centers++
                    if (centers > 40000) return emptyList()
                    val ya = max(0, y - 6)
                    val yb = min(mh - 1, y + 6)
                    val xa = max(0, x - 6)
                    val xb = min(mw - 1, x + 6)
                    for (yy in ya..yb) for (xx in xa..xb) mask[yy * mw + xx] = 0
                }
            }
        }

        // точки линий
        val cap = 30000
        val xs = FloatArray(cap)
        val ys = FloatArray(cap)
        var n = 0
        for (y in 0 until mh) {
            for (x in 0 until mw) {
                if (mask[y * mw + x].toInt() == 1) {
                    if (n >= cap) return emptyList()
                    xs[n] = x.toFloat()
                    ys[n] = y.toFloat()
                    n++
                }
            }
        }
        if (n < 60) return emptyList()

        val minLen = max(45f, r * 2.2f)
        val alive = BooleanArray(n) { true }
        val idx = IntArray(n)
        val inl = IntArray(n)
        val ts = FloatArray(n)
        val segs = ArrayList<FloatArray>()

        for (iter in 0 until 7) {
            var m = 0
            for (i in 0 until n) if (alive[i]) idx[m++] = i
            if (m < 40) break

            var bestC = 0
            var bnx = 0f
            var bny = 0f
            var box = 0f
            var boy = 0f
            for (k in 0 until 260) {
                val i = idx[rnd.nextInt(m)]
                val j = idx[rnd.nextInt(m)]
                val dx = xs[j] - xs[i]
                val dy = ys[j] - ys[i]
                val len = sqrt(dx * dx + dy * dy)
                if (len < 25f) continue
                val nx = -dy / len
                val ny = dx / len
                var c = 0
                for (q in 0 until m) {
                    val p = idx[q]
                    val d = (xs[p] - xs[i]) * nx + (ys[p] - ys[i]) * ny
                    if (d > -2f && d < 2f) c++
                }
                if (c > bestC) {
                    bestC = c; bnx = nx; bny = ny; box = xs[i]; boy = ys[i]
                }
            }
            if (bestC < 30) break

            // уточнение (метод наименьших квадратов по инлайерам)
            var cnt = 0
            var sx = 0.0
            var sy = 0.0
            for (q in 0 until m) {
                val p = idx[q]
                val d = (xs[p] - box) * bnx + (ys[p] - boy) * bny
                if (d > -2.5f && d < 2.5f) {
                    sx += xs[p]; sy += ys[p]; cnt++
                }
            }
            if (cnt < 30) break
            val mx = (sx / cnt).toFloat()
            val my = (sy / cnt).toFloat()
            var sxx = 0.0
            var syy = 0.0
            var sxy = 0.0
            for (q in 0 until m) {
                val p = idx[q]
                val d = (xs[p] - box) * bnx + (ys[p] - boy) * bny
                if (d > -2.5f && d < 2.5f) {
                    val ax = (xs[p] - mx).toDouble()
                    val ay = (ys[p] - my).toDouble()
                    sxx += ax * ax; syy += ay * ay; sxy += ax * ay
                }
            }
            val ang = 0.5 * atan2(2 * sxy, sxx - syy)
            val ddx = cos(ang).toFloat()
            val ddy = sin(ang).toFloat()

            var k2 = 0
            for (q in 0 until m) {
                val p = idx[q]
                val d = (xs[p] - mx) * (-ddy) + (ys[p] - my) * ddx
                if (d > -2.2f && d < 2.2f) {
                    inl[k2] = p
                    ts[k2] = (xs[p] - mx) * ddx + (ys[p] - my) * ddy
                    k2++
                }
            }
            if (k2 == 0) break
            val sorted = ts.copyOf(k2)
            java.util.Arrays.sort(sorted)
            var cs = sorted[0]
            var prev = sorted[0]
            var bs = cs
            var be = cs
            for (q in 1 until k2) {
                if (sorted[q] - prev > 10f) {
                    if (prev - cs > be - bs) {
                        bs = cs; be = prev
                    }
                    cs = sorted[q]
                }
                prev = sorted[q]
            }
            if (prev - cs > be - bs) {
                bs = cs; be = prev
            }
            if (be - bs >= minLen) {
                segs.add(
                    floatArrayOf(
                        x0 + mx + ddx * bs, y0 + my + ddy * bs,
                        x0 + mx + ddx * be, y0 + my + ddy * be
                    )
                )
            }
            for (q in 0 until k2) alive[inl[q]] = false
        }
        return segs
    }

    // ── продление линии с отражениями до лузы ──
    private fun trace(kind: Int, sx: Float, sy: Float, ddx: Float, ddy: Float, inner: RectF, r: Float, k: Float): Route {
        val pts = ArrayList<PointF>()
        pts.add(PointF(sx, sy))
        var x = sx.coerceIn(inner.left, inner.right)
        var y = sy.coerceIn(inner.top, inner.bottom)
        var dx = ddx
        var dy = ddy
        var pocket: PointF? = null
        for (i in 0 until 14) {
            val tx = if (dx > 1e-5f) (inner.right - x) / dx else if (dx < -1e-5f) (inner.left - x) / dx else Float.MAX_VALUE
            val ty = if (dy > 1e-5f) (inner.bottom - y) / dy else if (dy < -1e-5f) (inner.top - y) / dy else Float.MAX_VALUE
            val t = min(tx, ty)
            if (t == Float.MAX_VALUE) break
            val nx = x + dx * t
            val ny = y + dy * t
            pts.add(PointF(nx, ny))
            val pk = pocketAt(nx, ny, inner, r, k)
            if (pk != null) {
                pocket = pk
                break
            }
            if (tx <= ty) dx = -dx
            if (ty <= tx) dy = -dy
            x = nx
            y = ny
        }
        return Route(kind, pts, pocket)
    }

    private fun pocketAt(x: Float, y: Float, inner: RectF, r: Float, k: Float): PointF? {
        val cap = k * r
        val corners = arrayOf(
            PointF(inner.left, inner.top), PointF(inner.right, inner.top),
            PointF(inner.left, inner.bottom), PointF(inner.right, inner.bottom)
        )
        for (c in corners) if (hypot(x - c.x, y - c.y) < cap) return c
        val cx = (inner.left + inner.right) / 2f
        val side = cap * 0.75f
        if ((abs(y - inner.top) < 1.5f || abs(y - inner.bottom) < 1.5f) && abs(x - cx) < side) {
            return PointF(cx, y)
        }
        return null
    }
}

// ───────────────────────── Оверлей ─────────────────────────

class OverlayView(ctx: Context) : View(ctx) {
    @Volatile private var frame: Frame? = null
    @Volatile private var debug = false

    private fun stroke(color: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        strokeWidth = w
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Белый цвет НЕ используем, чтобы анализатор не принимал наши линии за линии игры
    private val pObj = stroke(Color.rgb(255, 225, 0), 5f)
    private val pCue = stroke(Color.rgb(255, 64, 200), 5f)
    private val pPocket = stroke(Color.rgb(0, 255, 80), 6f)
    private val pTable = stroke(Color.rgb(0, 255, 0), 2f)
    private val pInner = stroke(Color.rgb(255, 140, 0), 2f)
    private val pSeg = stroke(Color.rgb(255, 0, 0), 2f)

    fun setFrame(f: Frame?, d: Boolean) {
        frame = f
        debug = d
        postInvalidate()
    }

    override fun onDraw(c: Canvas) {
        val f = frame ?: return
        for (rt in f.routes) {
            val p = Path()
            for ((i, pt) in rt.pts.withIndex()) if (i == 0) p.moveTo(pt.x, pt.y) else p.lineTo(pt.x, pt.y)
            c.drawPath(p, if (rt.kind == 0) pCue else pObj)
            val pk = rt.pocket
            if (pk != null) c.drawCircle(pk.x, pk.y, f.r * 1.3f, pPocket)
        }
        if (debug) {
            c.drawRect(f.table, pTable)
            c.drawRect(f.inner, pInner)
            for (s in f.segs) c.drawLine(s[0], s[1], s[2], s[3], pSeg)
            val g = f.g
            if (g != null) c.drawCircle(g.x, g.y, f.r, pSeg)
        }
    }
}

// ───────────────────────── Сервис: захват экрана + оверлей ─────────────────────────

class OverlayService : Service() {
    private var mp: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private lateinit var wm: WindowManager
    private var view: OverlayView? = null
    private var lp: WindowManager.LayoutParams? = null
    private val thread = HandlerThread("cue-capture")
    private lateinit var handler: Handler
    private val main = Handler(Looper.getMainLooper())
    private val analyzer = Analyzer()
    private var bmp: Bitmap? = null
    private var pix = IntArray(0)
    private var curW = 0
    private var curH = 0
    private var dpi = 0
    private var last = 0L
    private var running = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread.start()
        handler = Handler(thread.looper)
    }

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        startFg()
        val code = intent?.getIntExtra("code", 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra("data", Intent::class.java)
        } else {
            intent?.getParcelableExtra<Intent>("data")
        }
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(code, data)
        mp = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, handler)
        addOverlay()
        setupCapture()
        running = true
        return START_NOT_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("cue", "CueAssist", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, OverlayService::class.java).setAction("STOP"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val act = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_delete), "Стоп", stop
        ).build()
        val n = Notification.Builder(this, "cue")
            .setContentTitle("CueAssist работает")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .addAction(act)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    @Suppress("DEPRECATION")
    private fun realSize(): IntArray {
        val dm = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        return intArrayOf(dm.widthPixels, dm.heightPixels, dm.densityDpi)
    }

    private fun addOverlay() {
        val s = realSize()
        val p = WindowManager.LayoutParams(
            s[0], s[1],
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        p.x = 0
        p.y = 0
        if (Build.VERSION.SDK_INT >= 28) {
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val v = OverlayView(this)
        wm.addView(v, p)
        view = v
        lp = p
    }

    private fun resizeOverlay() {
        val v = view ?: return
        val p = lp ?: return
        val s = realSize()
        p.width = s[0]
        p.height = s[1]
        try {
            wm.updateViewLayout(v, p)
        } catch (e: Exception) {
        }
    }

    private fun setupCapture() {
        val s = realSize()
        curW = s[0]
        curH = s[1]
        dpi = s[2]
        val old = reader
        val rd = ImageReader.newInstance(curW, curH, PixelFormat.RGBA_8888, 2)
        rd.setOnImageAvailableListener(ImageReader.OnImageAvailableListener { r -> onImage(r) }, handler)
        reader = rd
        val d = vd
        if (d == null) {
            vd = mp!!.createVirtualDisplay(
                "cue", curW, curH, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, rd.surface, null, null
            )
        } else {
            d.resize(curW, curH, dpi)
            d.surface = rd.surface
        }
        old?.close()
    }

    private fun onImage(r: ImageReader) {
        val img = (try {
            r.acquireLatestImage()
        } catch (e: Exception) {
            null
        }) ?: return
        try {
            val now = SystemClock.uptimeMillis()
            if (now - last < 90) return
            last = now

            val s = realSize()
            if (s[0] != curW || s[1] != curH) {
                handler.post { setupCapture() }
                main.post { resizeOverlay() }
                return
            }

            val plane = img.planes[0]
            val stride = plane.rowStride / 4
            var b = bmp
            if (b == null || b.width != stride || b.height != curH) {
                b?.recycle()
                b = Bitmap.createBitmap(stride, curH, Bitmap.Config.ARGB_8888)
                bmp = b
                pix = IntArray(stride * curH)
            }
            val buf = plane.buffer
            buf.rewind()
            b!!.copyPixelsFromBuffer(buf)
            b.getPixels(pix, 0, stride, 0, 0, stride, curH)

            val pr = getSharedPreferences("cfg", Context.MODE_PRIVATE)
            val cfg = Cfg(
                pr.getInt("rad", 16) / 10f,
                pr.getInt("margin", 28).toFloat(),
                pr.getInt("pocket", 24) / 10f,
                pr.getBoolean("debug", false)
            )
            val f = analyzer.analyze(pix, stride, curW, curH, cfg)
            view?.setFrame(f, cfg.debug)
        } catch (e: Exception) {
        } finally {
            img.close()
        }
    }

    override fun onDestroy() {
        running = false
        try { vd?.release() } catch (e: Exception) {}
        try { reader?.close() } catch (e: Exception) {}
        try { mp?.stop() } catch (e: Exception) {}
        try { view?.let { wm.removeView(it) } } catch (e: Exception) {}
        thread.quitSafely()
        super.onDestroy()
    }
}

// ───────────────────────── Главный экран ─────────────────────────

class MainActivity : Activity() {
    private val reqCap = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(40, 40, 40, 40)
        val sv = ScrollView(this)
        sv.addView(root)
        setContentView(sv)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 2)
        }

        val info = TextView(this)
        info.text = "CueAssist: продлевает короткие линии игры с отскоками до лузы.\n" +
                "1) Разрешить поверх окон  2) Запустить  3) Откройте игру."
        root.addView(info)

        fun slider(label: String, key: String, min: Int, max: Int, def: Int, fmt: (Int) -> String) {
            val tv = TextView(this)
            val sb = SeekBar(this)
            sb.max = max - min
            val cur = p.getInt(key, def)
            sb.progress = cur - min
            tv.text = label + ": " + fmt(cur)
            tv.setPadding(0, 30, 0, 0)
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, u: Boolean) {
                    val x = v + min
                    p.edit().putInt(key, x).apply()
                    tv.text = label + ": " + fmt(x)
                }

                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
            root.addView(tv)
            root.addView(sb)
        }

        val b1 = Button(this)
        b1.text = "1. Разрешить поверх других окон"
        b1.setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        root.addView(b1)

        val b2 = Button(this)
        b2.text = "2. Запустить"
        b2.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Сначала дайте разрешение (кнопка 1)", Toast.LENGTH_LONG).show()
            } else {
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(mpm.createScreenCaptureIntent(), reqCap)
            }
        }
        root.addView(b2)

        val b3 = Button(this)
        b3.text = "Стоп"
        b3.setOnClickListener { stopService(Intent(this, OverlayService::class.java)) }
        root.addView(b3)

        slider("Радиус шара (% ширины стола)", "rad", 8, 30, 16) { (it / 10f).toString() }
        slider("Отступ борта (px)", "margin", 0, 100, 28) { it.toString() }
        slider("Размер лузы (× радиус шара)", "pocket", 10, 50, 24) { (it / 10f).toString() }

        val cb = CheckBox(this)
        cb.text = "Отладка (рамки стола и найденные линии)"
        cb.isChecked = p.getBoolean("debug", false)
        cb.setOnCheckedChangeListener { _, v -> p.edit().putBoolean("debug", v).apply() }
        cb.setPadding(0, 30, 0, 0)
        root.addView(cb)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqCap && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, OverlayService::class.java)
            i.putExtra("code", resultCode)
            i.putExtra("data", data)
            startForegroundService(i)
            moveTaskToBack(true)
        }
    }
}
