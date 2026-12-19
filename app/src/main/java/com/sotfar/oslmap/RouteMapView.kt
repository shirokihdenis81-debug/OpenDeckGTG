package com.sotfar.oslmap

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import org.json.JSONObject
import kotlin.math.*

/** Same projection as the OSL Map web page (d3.geoAlbersUsa lower 48, scale 1300, 975x610 canvas). */
object Albers {
    private const val R = PI / 180
    private const val K = 1300.0
    private val n: Double
    private val c: Double
    private val r0: Double
    private val dx: Double
    private val dy: Double

    init {
        val y0 = 29.5 * R; val y1 = 45.5 * R
        n = (sin(y0) + sin(y1)) / 2
        c = 1 + sin(y0) * (2 * n - sin(y0))
        r0 = sqrt(c) / n
        val cc = raw(-0.6 * R, 38.7 * R)
        dx = 487.5 - K * cc[0]; dy = 305.0 + K * cc[1]
    }

    private fun raw(l: Double, p: Double): DoubleArray {
        val r = sqrt(c - 2 * n * sin(p)) / n; val a = l * n
        return doubleArrayOf(r * sin(a), r0 - r * cos(a))
    }

    fun project(lat: Double, lon: Double): PointF {
        val q = raw((lon + 96) * R, lat * R)
        return PointF((dx + K * q[0]).toFloat(), (dy - K * q[1]).toFloat())
    }
}

/**
 * Offline route map, drawn like the web page:
 * states, Interstates (orange), US highways (grey), the permit route as a yellow dashed line
 * along the road-snapped geometry, numbered maneuver points, caution triangles, highway shields,
 * your position. Pinch / drag / double-tap, + − Fit buttons live in the layout.
 */
class RouteMapView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    // ---- base map (loaded once from assets) ----
    private class Base(val land: Path, val borders: Path, val inter: Path, val us: Path,
                       val roadLabels: List<Triple<String, Boolean, PointF>>, val stateNames: List<Pair<String, PointF>>)
    companion object { @Volatile private var base: Base? = null }

    // ---- route ----
    private var steps: List<Step> = emptyList()
    private var pts: List<PointF> = emptyList()
    private var routePath = Path()
    /** local legs with no road line (detours, farm roads, last mile): thin dotted, like the planner */
    private var gapPath = Path()
    private val pGap = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF7B2CBF.toInt(); alpha = 150; strokeCap = Paint.Cap.ROUND }
    private var fit = RectF(0f, 0f, 975f, 610f)
    private var me: PointF? = null
    var nextIndex = -1
    /** follow the truck while navigating; a pan pauses it, it comes back by itself after a few seconds */
    var follow = false
    /** navigation running: keep the truck centred at a fixed zoom */
    var navMode = false
    private var lastTouch = 0L
    /** route points from the planner on the map: numbers, and "!" triangles where to watch the signs */
    var showPoints = true

    // view transform: screen = (map - origin) * scale
    private var scale = 1f
    private var ox = 0f
    private var oy = 0f
    private var fitted = false

    private val dp = resources.displayMetrics.density
    // day map, same as the web planner in light mode
    private val pLand = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFECEEE8.toInt(); style = Paint.Style.FILL }
    private val pBorder = stroke(0xFFB9BDB3.toInt(), 1f)
    private val pUS = stroke(0xFFE8892B.toInt(), 2f)          // US routes: orange
    private val pI = stroke(0xFF1A4FA0.toInt(), 3.6f)         // Interstates: blue
    private val pRoute = stroke(0xFF7B2CBF.toInt(), 4f).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }   // permit route: purple dashes
    private val pCase = stroke(Color.WHITE, 8f).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pRing = stroke(0xFF1C1F24.toInt(), 2f)
    private val pNum = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val pText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFEEF0F2.toInt(); typeface = Typeface.DEFAULT_BOLD }
    private val pHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF121417.toInt(); style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; typeface = Typeface.DEFAULT_BOLD }
    private val pState = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF6B7178.toInt(); textAlign = Paint.Align.CENTER }
    private val pShield = Paint(Paint.ANTI_ALIAS_FLAG)

    // state road maps (OpenStreetMap, downloaded per state): motorway/trunk, primary, secondary, tertiary
    private val pOsm = arrayOf(stroke(0xFF1A4FA0.toInt(), 3f), stroke(0xFFE8892B.toInt(), 2.2f), stroke(0xFFD9A400.toInt(), 1.6f), stroke(0xFF9AA0A6.toInt(), 1.1f))
    private val osmW = floatArrayOf(3f, 2.2f, 1.6f, 1.1f)
    /** map scale from which each road group is drawn (nav zoom is about 200 on a phone) */
    private val osmMin = floatArrayOf(8f, 12f, 25f, 60f)

    private fun stroke(c: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c; style = Paint.Style.STROKE; strokeWidth = w }

    init {
        setBackgroundColor(0xFFFFFFFF.toInt())
        if (base == null) Thread { base = loadBase(ctx); post { invalidate() } }.start()
        OfflineMaps.init(ctx) { postInvalidate() }
        pOsm.forEach { it.strokeCap = Paint.Cap.ROUND; it.strokeJoin = Paint.Join.ROUND }
    }

    // ---------- data ----------
    fun setRoute(list: List<Step>) {
        steps = list
        pts = list.map { Albers.project(it.lat, it.lon) }
        // the whole loaded route, point to point: purple dashes along the road line
        // (planner atlas or real roads), a thin dotted link where the leg has no road line
        val p = Path(); val g = Path()
        for (k in 1 until list.size) {
            val s = list[k]
            val a = pts[k - 1]
            if (s.snapped || s.line) {
                p.moveTo(a.x, a.y)
                for (v in s.via) { val q = Albers.project(v.first, v.second); p.lineTo(q.x, q.y) }
                p.lineTo(pts[k].x, pts[k].y)
            } else { g.moveTo(a.x, a.y); g.lineTo(pts[k].x, pts[k].y) }
        }
        routePath = p; gapPath = g
        val b = RectF(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
        val pad = max(20f, max(b.width(), b.height()) * 0.12f)
        b.inset(-pad, -pad)
        fit = b; fitted = false
        invalidate()
    }

    fun setMe(lat: Double?, lon: Double?) {
        me = if (lat == null || lon == null) null else Albers.project(lat, lon)
        // while navigating, go back to following the truck 8 s after the driver touched the map
        if (navMode && !follow && width > 0 && System.currentTimeMillis() - lastTouch > 8000) { follow = true; zoomTo(navScale()) }
        if (follow && me != null) centerOn(me!!)
        invalidate()
    }

    // ---------- view ----------
    fun fitRoute() { follow = false; doFit(); invalidate() }
    fun zoomBy(f: Float) { zoomAt(f, width / 2f, height / 2f) }
    /** Fixed navigation zoom: about 15 miles across the map. */
    private fun navScale() = width / 5.2f   // 1 map unit ~ 2.9 mi

    fun recenter() {
        if (width == 0) { post { recenter() }; return }
        follow = true; me?.let { zoomTo(navScale()); centerOn(it) }; invalidate()
    }

    /** Show a maneuver (Next button / list tap) at the navigation zoom; GPS follow resumes after a pause. */
    fun focusStep(k: Int) {
        val p = pts.getOrNull(k) ?: return
        if (width == 0) { post { focusStep(k) }; return }
        fitted = true
        follow = false; lastTouch = System.currentTimeMillis()
        zoomTo(navScale()); centerOn(p); invalidate()
    }

    private fun doFit() {
        if (width == 0) return
        scale = min(width / fit.width(), height / fit.height())
        ox = fit.centerX() - width / 2f / scale
        oy = fit.centerY() - height / 2f / scale
        fitted = true
    }
    private fun zoomTo(s: Float) { val cx = ox + width / 2f / scale; val cy = oy + height / 2f / scale; scale = s; ox = cx - width / 2f / scale; oy = cy - height / 2f / scale }
    private fun centerOn(p: PointF) { ox = p.x - width / 2f / scale; oy = p.y - height / 2f / scale }
    private fun zoomAt(f: Float, sx: Float, sy: Float) {
        val mx = ox + sx / scale; val my = oy + sy / scale
        scale = (scale * f).coerceIn(0.3f, 3000f)
        lastTouch = System.currentTimeMillis()
        ox = mx - sx / scale; oy = my - sy / scale
        invalidate()
    }

    // ---------- touch ----------
    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { if (!navMode) follow = false; zoomAt(d.scaleFactor, d.focusX, d.focusY); return true }
    })
    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dX: Float, dY: Float): Boolean {
            follow = false; lastTouch = System.currentTimeMillis(); ox += dX / scale; oy += dY / scale; invalidate(); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean { zoomAt(2f, e.x, e.y); return true }
    })

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)   // the screen scrolls; the map must keep the finger
        scaler.onTouchEvent(e); gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }

    // ---------- draw ----------
    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (!fitted) doFit()
        val b = base
        val k = 1f / scale               // 1 screen px in map units
        val vis = RectF(ox, oy, ox + width / scale, oy + height / scale)
        // downloaded state maps in view; once zoomed in on one, they replace the rough built-in roads
        val osm = if (scale >= osmMin[0]) OfflineMaps.visible(vis) else emptyList()
        val cx = vis.centerX(); val cy = vis.centerY()
        val osmHere = scale >= 12f && osm.any { it.state.box.contains(cx, cy) }
        c.save()
        c.scale(scale, scale); c.translate(-ox, -oy)
        if (b != null) {
            c.drawPath(b.land, pLand)
            pBorder.strokeWidth = 1f * dp * k; c.drawPath(b.borders, pBorder)
            if (!osmHere) {
                pUS.strokeWidth = 2f * dp * k; c.drawPath(b.us, pUS)
                pI.strokeWidth = 3.6f * dp * k; c.drawPath(b.inter, pI)
            }
        }
        for (g in 3 downTo 0) {
            if (scale < osmMin[g]) continue
            pOsm[g].strokeWidth = osmW[g] * dp * k
            for (r in osm) for (t in r.tiles) { val p = t.paths[g] ?: continue; if (RectF.intersects(t.box, vis)) c.drawPath(p, pOsm[g]) }
        }
        pCase.strokeWidth = 8f * dp * k; c.drawPath(routePath, pCase)
        pRoute.strokeWidth = 4f * dp * k
        pRoute.pathEffect = DashPathEffect(floatArrayOf(9f * dp * k, 6f * dp * k), 0f)
        c.drawPath(routePath, pRoute)
        pGap.strokeWidth = 2.5f * dp * k
        pGap.pathEffect = DashPathEffect(floatArrayOf(1f * dp * k, 6f * dp * k), 0f)
        c.drawPath(gapPath, pGap)
        c.restore()

        // labels and markers in screen space (constant size)
        if (osmHere && scale > 40f) {
            val done = HashSet<String>(); var n = 0
            loop@ for (r in osm) for (t in r.tiles) {
                if (!RectF.intersects(t.box, vis)) continue
                for (l in t.labels) {
                    if (!vis.contains(l.p.x, l.p.y) || !done.add(l.ref)) continue
                    val num = if (l.interstate || l.ref.startsWith("US ")) l.ref.substringAfter(' ') else l.ref
                    shield(c, num, l.interstate, sx(l.p.x), sy(l.p.y), 1.5f)
                    if (++n > 40) break@loop
                }
            }
        }
        if (b != null) {
            pState.textSize = 11f * dp
            if (scale < 40f) for ((name, p) in b.stateNames) if (vis.contains(p.x, p.y)) c.drawText(name, sx(p.x), sy(p.y), pState)
            if (scale > 2.5f && !osmHere) {
                var n = 0
                for ((name, inter, p) in b.roadLabels) {
                    if (!vis.contains(p.x, p.y)) continue
                    if (++n > 80) break
                    shield(c, name.substringAfter('-'), inter, sx(p.x), sy(p.y), 1.5f)
                }
            }
        }
        // route points from the planner, drawn like the planner: numbered circles (green start, red finish),
        // a yellow triangle with "!" where the driver must watch the signs (detour, local road, construction)
        if (showPoints) for ((i, p) in pts.withIndex()) {
            if (!vis.contains(p.x, p.y)) continue
            val s = steps[i]; val x = sx(p.x); val y = sy(p.y)
            val isNext = i == nextIndex
            val done = nextIndex >= 0 && i < nextIndex
            val end = i == 0 || i == pts.size - 1
            val r = (if (isNext) 14f else 10f) * dp
            if (s.caution && !end) {
                val tri = Path().apply { moveTo(x, y - r * 1.5f); lineTo(x + r * 1.45f, y + r); lineTo(x - r * 1.45f, y + r); close() }
                pFill.color = if (done) 0xFFD9D2A0.toInt() else 0xFFFFCC00.toInt(); c.drawPath(tri, pFill)
                pRing.color = if (isNext) 0xFF16181B.toInt() else 0xFF111111.toInt(); pRing.strokeWidth = (if (isNext) 2.5f else 1.5f) * dp
                pRing.strokeJoin = Paint.Join.ROUND; c.drawPath(tri, pRing)
                pNum.color = 0xFF111111.toInt(); pNum.textSize = r * 1.35f
                c.drawText("!", x, y + r * 0.72f, pNum)
            } else {
                pFill.color = when { done -> 0xFF9AA2AB.toInt(); i == 0 -> 0xFF2E8B57.toInt(); i == pts.size - 1 -> 0xFFC8102E.toInt(); else -> 0xFF7B2CBF.toInt() }
                c.drawCircle(x, y, r, pFill)
                pRing.color = if (isNext) 0xFF16181B.toInt() else Color.WHITE; pRing.strokeWidth = (if (isNext) 3f else 2f) * dp
                c.drawCircle(x, y, r, pRing)
                pNum.color = Color.WHITE; pNum.textSize = (if (i >= 9) 9.5f else 11f) * dp * (if (isNext) 1.25f else 1f)
                c.drawText("${i + 1}", x, y + pNum.textSize * 0.36f, pNum)
            }
        }
        me?.let {
            val x = sx(it.x); val y = sy(it.y)
            pFill.color = 0x553399FF; c.drawCircle(x, y, 16 * dp, pFill)
            pFill.color = 0xFF3399FF.toInt(); c.drawCircle(x, y, 7 * dp, pFill)
            pRing.color = Color.WHITE; pRing.strokeWidth = 2.5f * dp; c.drawCircle(x, y, 7 * dp, pRing)
        }
    }

    private fun sx(x: Float) = (x - ox) * scale
    private fun sy(y: Float) = (y - oy) * scale

    private fun label(c: Canvas, t: String, x: Float, y: Float, color: Int = 0xFFEEF0F2.toInt()) {
        pText.textSize = 12.5f * dp; pHalo.textSize = 12.5f * dp; pHalo.strokeWidth = 3.5f * dp
        c.drawText(t, x, y, pHalo); pText.color = color; c.drawText(t, x, y, pText)
    }

    private fun shield(c: Canvas, name: String, interstate: Boolean, x: Float, y: Float, sz: Float, left: Boolean = false) {
        pNum.textSize = 10f * dp * sz
        val w = pNum.measureText(name) + 10 * dp * sz; val h = 15 * dp * sz
        val x0 = if (left) x - 22 * dp else x - w / 2
        val rect = RectF(x0, y - h / 2, x0 + w, y + h / 2)
        pShield.style = Paint.Style.FILL; pShield.color = if (interstate) 0xFF1A4FA0.toInt() else Color.WHITE
        c.drawRoundRect(rect, 3 * dp, 3 * dp, pShield)
        pShield.style = Paint.Style.STROKE; pShield.strokeWidth = 1 * dp; pShield.color = if (interstate) Color.WHITE else 0xFF222222.toInt()
        c.drawRoundRect(rect, 3 * dp, 3 * dp, pShield)
        pNum.color = if (interstate) Color.WHITE else 0xFF111111.toInt()
        c.drawText(name, rect.centerX(), rect.centerY() + pNum.textSize * 0.36f, pNum)
    }

    // ---------- loading ----------
    private fun loadBase(ctx: Context): Base {
        fun read(n: String) = ctx.assets.open(n).bufferedReader().use { it.readText() }
        val st = JSONObject(read("states.json"))
        val names = ArrayList<Pair<String, PointF>>()
        st.getJSONObject("names").let { o -> o.keys().forEach { k -> val a = o.getJSONArray(k); names += k to PointF(a.getDouble(0).toFloat(), a.getDouble(1).toFloat()) } }
        val rd = JSONObject(read("roads.json"))
        val inter = Path(); val us = Path()
        val net = rd.getJSONObject("N")
        net.keys().forEach { name ->
            val target = if (name.startsWith("I-")) inter else us
            val segs = net.getJSONArray(name)
            for (i in 0 until segs.length()) {
                val s = segs.getJSONArray(i)
                if (s.length() < 4) continue
                target.moveTo(s.getDouble(0).toFloat(), s.getDouble(1).toFloat())
                var j = 2
                while (j + 1 < s.length()) { target.lineTo(s.getDouble(j).toFloat(), s.getDouble(j + 1).toFloat()); j += 2 }
            }
        }
        val labels = ArrayList<Triple<String, Boolean, PointF>>()
        val L = rd.getJSONArray("L")
        for (i in 0 until L.length()) {
            val a = L.getJSONArray(i)
            labels += Triple(a.getString(0), a.getString(1) == "I", PointF(a.getDouble(2).toFloat(), a.getDouble(3).toFloat()))
        }
        return Base(svgPath(st.getString("land")), svgPath(st.getString("borders")), inter, us, labels, names)
    }

    /** d3 path strings here only use M, L, Z with absolute numbers. */
    private fun svgPath(d: String): Path {
        val p = Path()
        var i = 0; var cmd = 'M'
        val num = DoubleArray(2); var ni = 0
        val sb = StringBuilder()
        fun flushNum() {
            if (sb.isEmpty()) return
            num[ni++] = sb.toString().toDouble(); sb.setLength(0)
            if (ni == 2) {
                if (cmd == 'M') { p.moveTo(num[0].toFloat(), num[1].toFloat()); cmd = 'L' } else p.lineTo(num[0].toFloat(), num[1].toFloat())
                ni = 0
            }
        }
        while (i < d.length) {
            val ch = d[i]
            when {
                ch == 'M' || ch == 'L' -> { flushNum(); cmd = ch; ni = 0 }
                ch == 'Z' -> { flushNum(); p.close(); ni = 0 }
                ch == ',' || ch == ' ' -> flushNum()
                ch == '-' && sb.isNotEmpty() -> { flushNum(); sb.append(ch) }
                else -> sb.append(ch)
            }
            i++
        }
        flushNum()
        return p
    }
}
