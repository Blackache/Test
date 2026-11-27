package com.trainer.cueassist

import kotlin.math.*

class Seg(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val kind: Int)

class Scene(
    val ok: Boolean, val w: Int, val h: Int,
    val l: Float = 0f, val t: Float = 0f, val rt: Float = 0f, val bt: Float = 0f,
    val r: Float = 0f,
    val cue: FloatArray? = null,
    val balls: List<FloatArray> = emptyList(),
    val dir: FloatArray? = null,
    val org: FloatArray? = null,
    val skip: Float = 0f
)

object Detector {
    private const val BIG = 1_000_000

    private fun chamfer(d: IntArray, fg: BooleanArray, w: Int, h: Int) {
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                if (!fg[i]) continue
                var v = d[i]
                if (x > 0) v = min(v, d[i - 1] + 3)
                if (y > 0) {
                    val up = i - w
                    v = min(v, d[up] + 3)
                    if (x > 0) v = min(v, d[up - 1] + 4)
                    if (x < w - 1) v = min(v, d[up + 1] + 4)
                }
                d[i] = v
            }
        }
        for (y in h - 1 downTo 0) {
            val row = y * w
            for (x in w - 1 downTo 0) {
                val i = row + x
                if (!fg[i]) continue
                var v = d[i]
                if (x < w - 1) v = min(v, d[i + 1] + 3)
                if (y < h - 1) {
                    val dn = i + w
                    v = min(v, d[dn] + 3)
                    if (x < w - 1) v = min(v, d[dn + 1] + 4)
                    if (x > 0) v = min(v, d[dn - 1] + 4)
                }
                d[i] = v
            }
        }
    }

    private fun kmeans(xs: FloatArray, ys: FloatArray, cnt: Int, k: Int): List<FloatArray> {
        if (cnt <= 0) return emptyList()
        if (k <= 1 || cnt == 1) {
            var sx = 0.0; var sy = 0.0
            for (i in 0 until cnt) { sx += xs[i]; sy += ys[i] }
            return listOf(floatArrayOf((sx / cnt).toFloat(), (sy / cnt).toFloat()))
        }
        var mx = 0f; var my = 0f
        for (i in 0 until cnt) { mx += xs[i]; my += ys[i] }
        mx /= cnt; my /= cnt
        val cx = FloatArray(k); val cy = FloatArray(k)
        var best = -1f; var bi = 0
        for (i in 0 until cnt) {
            val d = (xs[i] - mx) * (xs[i] - mx) + (ys[i] - my) * (ys[i] - my)
            if (d > best) { best = d; bi = i }
        }
        cx[0] = xs[bi]; cy[0] = ys[bi]
        for (j in 1 until k) {
            best = -1f; bi = 0
            for (i in 0 until cnt) {
                var dm = Float.MAX_VALUE
                for (q in 0 until j) {
                    val d = (xs[i] - cx[q]) * (xs[i] - cx[q]) + (ys[i] - cy[q]) * (ys[i] - cy[q])
                    if (d < dm) dm = d
                }
                if (dm > best) { best = dm; bi = i }
            }
            cx[j] = xs[bi]; cy[j] = ys[bi]
        }
        val sx = FloatArray(k); val sy = FloatArray(k); val sn = IntArray(k)
        repeat(12) {
            sx.fill(0f); sy.fill(0f); sn.fill(0)
            for (i in 0 until cnt) {
                var bq = 0; var bd = Float.MAX_VALUE
                for (q in 0 until k) {
                    val d = (xs[i] - cx[q]) * (xs[i] - cx[q]) + (ys[i] - cy[q]) * (ys[i] - cy[q])
                    if (d < bd) { bd = d; bq = q }
                }
                sx[bq] += xs[i]; sy[bq] += ys[i]; sn[bq]++
            }
            for (q in 0 until k) {
                if (sn[q] > 0) { cx[q] = sx[q] / sn[q]; cy[q] = sy[q] / sn[q] }
            }
        }
        return List(k) { floatArrayOf(cx[it], cy[it]) }
    }

    private fun isAimWhite(px: IntArray, w: Int, h: Int, x: Int, y: Int): Boolean {
        if (x < 0 || y < 0 || x >= w || y >= h) return false
        val p = px[y * w + x]
        val r = (p shr 16) and 255
        val g = (p shr 8) and 255
        val b = p and 255
        val mn = min(r, min(g, b))
        val mx = max(r, max(g, b))
        return mn >= 185 && (mx - mn) <= 55
    }

    fun analyze(px: IntArray, w: Int, h: Int, cux: Int, cuy: Int): Scene {
        if (w < 64 || h < 64 || px.size < w * h) return Scene(false, w, h)
        val cloth = BooleanArray(w * h)
        val rowC = IntArray(h)
        for (y in 0 until h) {
            var c = 0
            val o = y * w
            for (x in 0 until w) {
                val p = px[o + x]
                val r = (p shr 16) and 255
                val g = (p shr 8) and 255
                val b = p and 255
                // Синее/бирюзовое сукно стола
                if (b >= 65 && b > r + 20 && g * 100 >= 48 * b) {
                    cloth[o + x] = true
                    c++
                }
            }
            rowC[y] = c
        }
        var maxRow = 0
        for (v in rowC) if (v > maxRow) maxRow = v
        if (maxRow < w * 0.25) return Scene(false, w, h)

        var y0 = -1; var y1 = -1
        for (y in 0 until h) {
            if (rowC[y] >= maxRow * 0.35) {
                if (y0 < 0) y0 = y
                y1 = y
            }
        }
        if (y0 < 0 || y1 <= y0) return Scene(false, w, h)

        val colC = IntArray(w)
        for (y in y0..y1) {
            val o = y * w
            for (x in 0 until w) if (cloth[o + x]) colC[x]++
        }
        var maxCol = 0
        for (v in colC) if (v > maxCol) maxCol = v
        var x0 = -1; var x1 = -1
        for (x in 0 until w) {
            if (colC[x] >= maxCol * 0.35) {
                if (x0 < 0) x0 = x
                x1 = x
            }
        }
        val tw = x1 - x0
        val th = y1 - y0
        if (x0 < 0 || x1 <= x0 || tw < w * 0.35f || th < h * 0.25f) return Scene(false, w, h)

        // Область поиска шаров с небольшим отступом от сукна
        val reg0 = max(2f, 0.010f * tw)
        val ix0 = max(0, (x0 + reg0).toInt())
        val iy0 = max(0, (y0 + reg0).toInt())
        val ix1 = min(w - 1, (x1 - reg0).toInt())
        val iy1 = min(h - 1, (y1 - reg0).toInt())
        val rw = ix1 - ix0 + 1
        val rh = iy1 - iy0 + 1
        if (rw < 40 || rh < 40) return Scene(false, w, h)

        val r0 = max(3f, 0.0165f * tw)
        val fg = BooleanArray(rw * rh)
        val d = IntArray(rw * rh)
        for (y in 0 until rh) {
            val sy = iy0 + y
            for (x in 0 until rw) {
                val i = y * rw + x
                val f = !cloth[sy * w + ix0 + x]
                fg[i] = f
                d[i] = if (f) BIG else 0
            }
        }
        chamfer(d, fg, rw, rh)

        // Оценка радиуса шара по локальным максимумам карты расстояний
        val vals = ArrayList<Float>()
        for (y in 1 until rh - 1) {
            val row = y * rw
            for (x in 1 until rw - 1) {
                val i = row + x
                val v = d[i]
                if (v < 6 || v >= BIG) continue
                if (d[i - 1] > v || d[i + 1] > v || d[i - rw] > v || d[i + rw] > v ||
                    d[i - rw - 1] > v || d[i - rw + 1] > v || d[i + rw - 1] > v || d[i + rw + 1] > v) continue
                val rv = v / 3f
                if (rv >= 0.55f * r0 && rv <= 1.55f * r0) vals.add(rv)
            }
        }
        var r = r0
        if (vals.size >= 3) {
            vals.sort()
            // Берём 60-й перцентиль, чтобы не занижать радиус из-за дискретизации
            r = vals[(vals.size * 0.6f).toInt().coerceIn(0, vals.lastIndex)]
        }

        // Мягкий порог выделения шаров, чтобы полосатые и бликующие шары не терялись
        val thr = max(3, (0.28f * r * 3f).toInt())
        val d2 = IntArray(rw * rh)
        for (i in 0 until rw * rh) d2[i] = if (fg[i] && d[i] >= thr) 0 else BIG
        chamfer(d2, fg, rw, rh)
        val lim = max(6, (1.05f * r * 3f).toInt())
        val reg = BooleanArray(rw * rh)
        for (i in 0 until rw * rh) reg[i] = fg[i] && d2[i] <= lim

        val seen = BooleanArray(rw * rh)
        val queue = IntArray(rw * rh)
        val centers = ArrayList<FloatArray>()
        val unit = PI.toFloat() * r * r

        for (s in 0 until rw * rh) {
            if (!reg[s] || seen[s]) continue
            var head = 0; var tail = 0
            queue[tail++] = s; seen[s] = true
            while (head < tail) {
                val i = queue[head++]
                val x = i % rw; val y = i / rw
                if (x > 0) {
                    val ni = i - 1
                    if (reg[ni] && !seen[ni]) { seen[ni] = true; queue[tail++] = ni }
                }
                if (x < rw - 1) {
                    val ni = i + 1
                    if (reg[ni] && !seen[ni]) { seen[ni] = true; queue[tail++] = ni }
                }
                if (y > 0) {
                    val ni = i - rw
                    if (reg[ni] && !seen[ni]) { seen[ni] = true; queue[tail++] = ni }
                }
                if (y < rh - 1) {
                    val ni = i + rw
                    if (reg[ni] && !seen[ni]) { seen[ni] = true; queue[tail++] = ni }
                }
            }
            val area = tail
            if (area < 0.22f * unit || area > 12f * unit) continue
            val ratio = area / unit
            val n = if (ratio <= 1.38f) 1 else min(8, max(2, (ratio + 0.25f).toInt()))
            if (n == 1) {
                var mx = 0.0; var my = 0.0
                for (q in 0 until tail) {
                    val idx = queue[q]
                    mx += idx % rw; my += idx / rw
                }
                centers.add(floatArrayOf(ix0 + (mx / tail).toFloat(), iy0 + (my / tail).toFloat()))
            } else {
                val step = max(1, area / 900)
                val m = (area + step - 1) / step
                val xs = FloatArray(m); val ys = FloatArray(m)
                var idxOut = 0
                var q = 0
                while (q < tail && idxOut < m) {
                    val idx = queue[q]
                    xs[idxOut] = (ix0 + idx % rw).toFloat()
                    ys[idxOut] = (iy0 + idx / rw).toFloat()
                    idxOut++
                    q += step
                }
                centers.addAll(kmeans(xs, ys, idxOut, n))
            }
        }

        // Отсеиваем только лунки (угловые и средние)
        val xm = (x0 + x1) / 2f
        val good = ArrayList<FloatArray>()
        for (c in centers) {
            var bad = false
            for (cx in floatArrayOf(x0.toFloat(), x1.toFloat())) {
                for (cy in floatArrayOf(y0.toFloat(), y1.toFloat())) {
                    if (hypot(c[0] - cx, c[1] - cy) < 1.65f * r) bad = true
                }
            }
            for (cy in floatArrayOf(y0.toFloat(), y1.toFloat())) {
                if (hypot(c[0] - xm, c[1] - cy) < 1.45f * r) bad = true
            }
            if (!bad) good.add(c)
        }

        // Поиск битка по светлоте/нейтральности в центре шара
        var cue: FloatArray? = null
        var bestScore = 0.35f
        val ri = max(2, (0.65f * r).toInt())
        for (c in good) {
            var tot = 0; var wh = 0
            for (dy in -ri..ri) {
                for (dx in -ri..ri) {
                    if (dx * dx + dy * dy > ri * ri) continue
                    val x = (c[0] + dx).roundToInt()
                    val y = (c[1] + dy).roundToInt()
                    if (x < 0 || y < 0 || x >= w || y >= h) continue
                    val p = px[y * w + x]
                    val pr = (p shr 16) and 255
                    val pg = (p shr 8) and 255
                    val pb = p and 255
                    val mn = min(pr, min(pg, pb))
                    val mxv = max(pr, max(pg, pb))
                    tot++
                    if (mn >= 175 && (mxv - mn) <= 65) wh++
                }
            }
            val score = if (tot > 0) wh.toFloat() / tot else 0f
            if (score > bestScore) {
                bestScore = score
                cue = c
            }
        }

        val balls = ArrayList<FloatArray>()
        for (c in good) {
            if (c !== cue) balls.add(c)
        }

        // Границы отражения центра битка (cux/cuy в промилле от ширины стола)
        val cuxF = tw * cux / 1000f
        val cuyF = tw * cuy / 1000f
        val limL = x0 + cuxF + r
        val limT = y0 + cuyF + r
        val limR = x1 - cuxF - r
        val limB = y1 - cuyF - r

        // Определение направления прицельной линии от центра битка
        var dirv: FloatArray? = null
        var orgv: FloatArray? = null
        var skip = 0f
        if (cue != null) {
            val bins = IntArray(360)
            val rin = 1.25f * r
            val rout = 4.2f * r
            val ro = rout.toInt() + 1
            for (dy in -ro..ro) {
                for (dx in -ro..ro) {
                    val dd = hypot(dx.toFloat(), dy.toFloat())
                    if (dd < rin || dd > rout) continue
                    if (isAimWhite(px, w, h, (cue[0] + dx).roundToInt(), (cue[1] + dy).roundToInt())) {
                        val a = ((Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).roundToInt() % 360) + 360) % 360
                        bins[a]++
                    }
                }
            }
            var best = -1; var bi = 0
            for (a in 0 until 360) {
                var sum = 0
                for (k in -3..3) sum += bins[(a + k + 360) % 360]
                if (sum > best) { best = sum; bi = a }
            }
            if (best >= 6) {
                var ux = cos(Math.toRadians(bi.toDouble())).toFloat()
                var uy = sin(Math.toRadians(bi.toDouble())).toFloat()
                val ox = cue[0]
                val oy = cue[1]

                // Уточняем угол через взвешенную линейную регрессию с якорем в центре битка (ox, oy)
                val maxT = hypot(w.toFloat(), h.toFloat())
                val startT = 1.2f * r
                repeat(2) {
                    val nx = -uy; val ny = ux
                    var sNum = 0.0; var sDen = 0.0; var cntPts = 0
                    var lastHit = startT
                    var t = startT
                    while (t <= maxT) {
                        var hitAny = false
                        for (k in -2..2) {
                            val pxX = (ox + ux * t + nx * k).roundToInt()
                            val pxY = (oy + uy * t + ny * k).roundToInt()
                            if (isAimWhite(px, w, h, pxX, pxY)) {
                                hitAny = true
                                cntPts++
                                // Проекция вектора от центра битка на текущее направление
                                val vx = pxX - ox
                                val vy = pxY - oy
                                val proj = vx * ux + vy * uy
                                if (proj > 0.5f) {
                                    // Угол точки относительно центра битка
                                    val angPt = atan2(vy.toDouble(), vx.toDouble())
                                    val angCur = atan2(uy.toDouble(), ux.toDouble())
                                    var diff = angPt - angCur
                                    while (diff > PI) diff -= 2.0 * PI
                                    while (diff < -PI) diff += 2.0 * PI
                                    val wgt = proj.toDouble()
                                    sNum += wgt * diff
                                    sDen += wgt
                                }
                            }
                        }
                        if (hitAny) lastHit = t else if (t - lastHit > max(8f, 1.2f * r)) break
                        t += 1f
                    }
                    if (cntPts >= 8 && sDen > 1e-6) {
                        val delta = (sNum / sDen).coerceIn(-0.08, 0.08)
                        val curAng = atan2(uy.toDouble(), ux.toDouble()) + delta
                        ux = cos(curAng).toFloat()
                        uy = sin(curAng).toFloat()
                    }
                    skip = lastHit
                }
                val lenU = hypot(ux, uy).coerceAtLeast(1e-6f)
                ux /= lenU; uy /= lenU
                dirv = floatArrayOf(ux, uy)
                orgv = floatArrayOf(ox, oy)
            }
        }

        return Scene(true, w, h, limL, limT, limR, limB, r, cue, balls, dirv, orgv, skip)
    }

    private fun wall(s: Scene, x: Float, y: Float, dx: Float, dy: Float): Pair<Float, Int> {
        var tx = Float.MAX_VALUE
        if (dx > 1e-6f) tx = (s.rt - x) / dx else if (dx < -1e-6f) tx = (s.l - x) / dx
        var ty = Float.MAX_VALUE
        if (dy > 1e-6f) ty = (s.bt - y) / dy else if (dy < -1e-6f) ty = (s.t - y) / dy
        return if (tx <= ty) Pair(max(0f, tx), 0) else Pair(max(0f, ty), 1)
    }

    private fun ray(
        s: Scene, x0: Float, y0: Float, dx0: Float, dy0: Float, kind: Int,
        bounces: Int, maxLen: Float, out: MutableList<Seg>
    ) {
        var x = x0; var y = y0; var dx = dx0; var dy = dy0
        var left = maxLen
        for (i in 0..bounces) {
            val (t, axis) = wall(s, x, y, dx, dy)
            val sg = min(t, left)
            if (sg > 0.5f) {
                out.add(Seg(x, y, x + dx * sg, y + dy * sg, kind))
            }
            left -= sg
            if (left <= 0.5f || t >= Float.MAX_VALUE * 0.5f) break
            x += dx * t; y += dy * t
            if (axis == 0) dx = -dx else dy = -dy
        }
    }

    fun predict(s: Scene): List<Seg> {
        val out = ArrayList<Seg>()
        val org = s.org; val dir = s.dir
        if (!s.ok || org == null || dir == null) return out

        var px = org[0]; var py = org[1]
        var dx = dir[0]; var dy = dir[1]
        val dd = 2f * s.r
        val tableDiag = hypot((s.rt - s.l).toDouble(), (s.bt - s.t).toDouble()).toFloat().coerceAtLeast(100f)
        var first = true

        for (iter in 0 until 6) {
            val (tw, axis) = wall(s, px, py, dx, dy)
            var tb = Float.MAX_VALUE
            var hb: FloatArray? = null
            for (b in s.balls) {
                val fx = b[0] - px; val fy = b[1] - py
                val proj = fx * dx + fy * dy
                if (proj <= 0f) continue
                val d2 = fx * fx + fy * fy - proj * proj
                if (d2 >= dd * dd) continue
                val t = proj - sqrt(max(0f, dd * dd - d2))
                if (t >= 0f && t < tb) {
                    tb = t
                    hb = b
                }
            }
            val hit = hb != null && tb < tw
            val len = if (hit) tb else tw

            // Продлеваем линию от битка/края штатной линии до шара или борта
            val sk = if (first) min(s.skip, max(0f, len * 0.35f)) else 0f
            if (len > sk + 1f) {
                out.add(Seg(px + dx * sk, py + dy * sk, px + dx * len, py + dy * len, 0))
            }
            first = false

            if (hit && hb != null) {
                val ix = px + dx * tb; val iy = py + dy * tb
                // Контур прицельного шара в точке соударения
                out.add(Seg(ix, iy, 0f, 0f, 3))

                // Линия прицельного шара (с отскоками от борта)
                val nx = (hb[0] - ix) / dd
                val ny = (hb[1] - iy) / dd
                ray(s, hb[0], hb[1], nx, ny, 1, 2, tableDiag * 1.4f, out)

                // Линия отскока битка после удара (с отскоком от борта)
                val dot = dx * nx + dy * ny
                var vx = dx - dot * nx
                var vy = dy - dot * ny
                val m = hypot(vx, vy)
                if (m > 0.05f) {
                    vx /= m; vy /= m
                    ray(s, ix, iy, vx, vy, 2, 2, tableDiag * 1.1f, out)
                }
                return out
            }

            if (tw >= Float.MAX_VALUE * 0.5f) break
            px += dx * tw; py += dy * tw
            if (axis == 0) dx = -dx else dy = -dy
        }
        return out
    }
}

/** Плавное сглаживание без резких срывов и дрожания */
class Smoother {
    private class Tr(var x: Float, var y: Float, var miss: Int)

    private val tracks = ArrayList<Tr>()
    private var prev: Scene? = null
    private var failN = 0
    private var cueP: FloatArray? = null
    private var cueMiss = 0
    private var dirP: FloatArray? = null
    private var orgP: FloatArray? = null
    private var skipP = 0f
    private var dirMiss = 0

    fun apply(s: Scene): Scene {
        val p = prev
        if (!s.ok) {
            failN++
            return if (p != null && failN < 8) p else s
        }
        failN = 0

        var l = s.l; var t = s.t; var rt = s.rt; var bt = s.bt; var r = s.r
        if (p != null && p.ok) {
            val aB = 0.25f
            l = p.l + (l - p.l) * aB
            t = p.t + (t - p.t) * aB
            rt = p.rt + (rt - p.rt) * aB
            bt = p.bt + (bt - p.bt) * aB
            r = p.r + (r - p.r) * 0.2f
        }

        // Плавное ведение битка
        val c = s.cue
        if (c != null) {
            val cp = cueP
            if (cp == null) {
                cueP = floatArrayOf(c[0], c[1])
            } else {
                val dist = hypot(c[0] - cp[0], c[1] - cp[1])
                val alpha = if (dist > 3f * r) 0.85f else 0.35f
                cueP = floatArrayOf(cp[0] + (c[0] - cp[0]) * alpha, cp[1] + (c[1] - cp[1]) * alpha)
            }
            cueMiss = 0
        } else {
            cueMiss++
            if (cueMiss > 6) cueP = null
        }

        // Трекинг шаров
        for (tr in tracks) tr.miss++
        for (b in s.balls) {
            var best: Tr? = null
            var bd = 0.9f * r
            for (tr in tracks) {
                val dd = hypot(b[0] - tr.x, b[1] - tr.y)
                if (dd < bd) { bd = dd; best = tr }
            }
            if (best != null) {
                val a = if (bd > 2f * r) 0.8f else 0.35f
                best.x += (b[0] - best.x) * a
                best.y += (b[1] - best.y) * a
                best.miss = 0
            } else {
                tracks.add(Tr(b[0], b[1], 0))
            }
        }
        tracks.removeAll { it.miss > 6 }

        val cp = cueP
        val balls = ArrayList<FloatArray>()
        for (tr in tracks) {
            if (cp != null && hypot(tr.x - cp[0], tr.y - cp[1]) < 0.85f * r) continue
            balls.add(floatArrayOf(tr.x, tr.y))
        }

        // Сглаживание направления и точки начала без резких срывов
        val d = s.dir; val o = s.org
        if (d != null && o != null) {
            val pd = dirP; val po = orgP
            if (pd != null && po != null) {
                val a0 = atan2(pd[1].toDouble(), pd[0].toDouble())
                val a1 = atan2(d[1].toDouble(), d[0].toDouble())
                var diff = a1 - a0
                while (diff > PI) diff -= 2.0 * PI
                while (diff < -PI) diff += 2.0 * PI

                val deg = Math.toDegrees(abs(diff))
                val alphaDir = when {
                    deg < 0.25 -> 0.08
                    deg < 4.0 -> 0.28
                    deg < 15.0 -> 0.55
                    else -> 0.85
                }
                val newAng = a0 + diff * alphaDir
                val nx = cos(newAng).toFloat()
                val ny = sin(newAng).toFloat()
                val nLen = hypot(nx, ny).coerceAtLeast(1e-6f)
                dirP = floatArrayOf(nx / nLen, ny / nLen)

                val alphaOrg = 0.35f
                orgP = floatArrayOf(po[0] + (o[0] - po[0]) * alphaOrg, po[1] + (o[1] - po[1]) * alphaOrg)
                skipP = skipP + (s.skip - skipP) * 0.3f
            } else {
                dirP = floatArrayOf(d[0], d[1])
                orgP = floatArrayOf(o[0], o[1])
                skipP = s.skip
            }
            dirMiss = 0
        } else {
            dirMiss++
            if (dirMiss > 7) {
                dirP = null; orgP = null
            }
        }

        val res = Scene(true, s.w, s.h, l, t, rt, bt, r, cueP, balls, dirP, orgP, skipP)
        prev = res
        return res
    }
}