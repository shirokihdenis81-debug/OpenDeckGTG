package com.sotfar.oslmap

import org.json.JSONObject
import kotlin.math.*

/** One maneuver from the permit route. */
data class Step(
    val road: String,
    val text: String,
    val lat: Double,
    val lon: Double,
    val via: List<Pair<Double, Double>> = emptyList(),
    /** part of a local detour (loop, frontage road, bridge/construction bypass): warn to follow signs */
    val caution: Boolean = false,
    /** miles from start, as printed in the permit (null if unknown) */
    val cum: Double? = null,
    /** true when the leg BEFORE this step follows real road geometry (OSM), not a straight line */
    val snapped: Boolean = false,
    /** maneuver kind for the arrow: straight, slight_right, right, sharp_right, slight_left, left, sharp_left, uturn, exit_right, exit_left, roundabout, merge */
    val turn: String = "",
    /** true when the point sits on the real junction found by the road server */
    val junction: Boolean = false,
    /** the driver placed this point by hand in the planner: road snapping never moves it */
    val manual: Boolean = false,
    /** via is the highway line drawn by the planner (road atlas), shown on the map */
    val line: Boolean = false
)

/** A phrase to speak. urgent = turn now / off route: also fire the loud alert. */
data class Prompt(val text: String, val urgent: Boolean)

/** What the UI shows after every GPS fix. */
data class NavState(
    val stepIndex: Int,          // index of the next maneuver in steps
    val distToNextM: Double,     // meters to the next maneuver along the route
    val alongM: Double,          // meters traveled along the route
    val totalM: Double,
    val speedMps: Double,
    val offRoute: Boolean,
    val finished: Boolean
)

/** Route geometry + position matching + voice prompt decisions. No Android code here. */
class NavEngine(val steps: List<Step>) {

    private val lat = ArrayList<Double>()
    private val lon = ArrayList<Double>()
    private val cum: DoubleArray
    val manAt: DoubleArray            // distance along the route of each maneuver
    val totalM: Double
    private val segSnapped: BooleanArray
    private val segLine: BooleanArray
    /** true if every leg follows real roads */
    val fullySnapped: Boolean get() = steps.drop(1).all { it.snapped }
    /** the route came from the planner already drawn along the highways */
    val fromPlanner: Boolean get() = steps.drop(1).any { it.line }

    init {
        require(steps.size >= 2) { "Route needs at least two points" }
        val man = ArrayList<Int>()
        val owner = ArrayList<Int>()          // which step each point belongs to
        for ((si, s) in steps.withIndex()) {
            for (v in s.via) { lat += v.first; lon += v.second; owner += si }
            lat += s.lat; lon += s.lon; owner += si
            man += lat.size - 1
        }
        // segment i runs pts[i] -> pts[i+1] and belongs to the step that owns pts[i+1]
        segSnapped = BooleanArray(max(0, lat.size - 1)) { steps[owner[it + 1]].snapped }
        segLine = BooleanArray(max(0, lat.size - 1)) { steps[owner[it + 1]].line }
        cum = DoubleArray(lat.size)
        for (i in 1 until lat.size) cum[i] = cum[i - 1] + dist(lat[i - 1], lon[i - 1], lat[i], lon[i])
        manAt = DoubleArray(man.size) { cum[man[it]] }
        totalM = cum.last()
    }

    // ---- position matching ----
    private var seg = 0
    private var along = 0.0
    private var offCount = 0
    private var offRoute = false
    private var offAnnounced = false

    /** Point on the route at a given distance (used by simulation). */
    fun pointAt(d: Double): Pair<Double, Double> {
        val x = d.coerceIn(0.0, totalM)
        var i = 0
        while (i < cum.size - 2 && cum[i + 1] < x) i++
        val len = cum[i + 1] - cum[i]
        val t = if (len > 0) (x - cum[i]) / len else 0.0
        return Pair(lat[i] + (lat[i + 1] - lat[i]) * t, lon[i] + (lon[i + 1] - lon[i]) * t)
    }

    /** Feed one GPS fix. Returns state plus any phrases to speak now. */
    // ---- manual "Next" ----
    private var minStep = 1
    /** Driver pressed Next: guide to maneuver k even if GPS hasn't passed the previous one. */
    fun skipTo(k: Int) { minStep = k.coerceIn(1, manAt.size - 1) }

    /** Feed one GPS fix (accuracyM = reported GPS accuracy, 0 if unknown). Returns state plus phrases to speak now. */
    fun update(fLat: Double, fLon: Double, speedMps: Double, accuracyM: Double = 0.0): Pair<NavState, List<Prompt>> {
        // search a window around the last segment; full scan if lost
        val from = if (offRoute) 0 else max(0, seg - 3)
        val to = if (offRoute) cum.size - 2 else min(cum.size - 2, seg + 300)
        var best = Double.MAX_VALUE; var bestSeg = seg; var bestAlong = along
        for (i in from..to) {
            val (d, t) = project(fLat, fLon, i)
            val a = cum[i] + t * (cum[i + 1] - cum[i])
            // small penalty for going backwards, so a parallel return road doesn't win
            val score = d + if (a < along - 300) 500.0 else 0.0
            if (score < best) { best = score; bestSeg = i; bestAlong = a }
        }
        val lateral = project(fLat, fLon, bestSeg).first
        // real road geometry: tight limit; straight-line guess between permit points: loose limit
        // a poor fix (big accuracy circle) gets more room; parked/creeping GPS drift never counts
        // planner route line (road atlas): medium limit, the atlas line can be a few hundred metres off the pavement
        val base = when {
            segSnapped.getOrElse(bestSeg) { false } -> OFF_ROUTE_SNAPPED_M
            segLine.getOrElse(bestSeg) { false } -> OFF_ROUTE_LINE_M
            else -> OFF_ROUTE_ROUGH_M
        }
        val limit = base + min(2 * accuracyM, 100.0)
        if (lateral <= limit) { offCount = 0; offRoute = false; offAnnounced = false }
        else if (speedMps > 2.0) offCount++
        if (offCount >= OFF_ROUTE_FIXES) offRoute = true
        if (!offRoute) { seg = bestSeg; along = bestAlong }

        val say = ArrayList<Prompt>()
        if (offRoute && !offAnnounced) { say += Prompt("Warning. You are off the permit route.", true); offAnnounced = true }

        var k = 1
        while (k < manAt.size && manAt[k] <= along + 5) k++
        if (k < minStep) k = minStep else minStep = k
        val finished = k >= manAt.size
        val distNext = if (finished) 0.0 else manAt[k] - along

        if (!offRoute) {
            if (finished && !finishSaid) { say += Prompt("You have reached the end of the permit route.", false); finishSaid = true }
            if (!finished) prompt(k, distNext, speedMps)?.let { say += it }
        }
        return Pair(NavState(k, distNext, along, totalM, speedMps, offRoute, finished), say)
    }

    // ---- voice prompts ----
    private val fired = HashMap<Int, Int>()   // maneuver -> closest stage already spoken
    private var finishSaid = false
    private val detourSaid = HashSet<Int>()

    /**
     * Stages, largest distance first. Highway (> 50 mph): 2 mi, 1 mi, ~15 s before.
     * City: 0.5 mi, 500 ft, final (~6 s before, at least 200 ft).
     * If several stages are crossed at once, only the closest one is spoken.
     */
    fun prompt(k: Int, d: Double, v: Double): Prompt? {
        val hw = v > HIGHWAY_MPS
        val lead = v * SPEECH_LEAD_S
        val stages: List<Pair<Double, String>> = if (hw) listOf(
            MI * 2 to "In 2 miles",
            MI to "In 1 mile",
            max(v * 15, 300.0) to "Now"
        ) else listOf(
            MI / 2 to "In half a mile",
            500 * FT to "In 500 feet",
            max(v * 6, 200 * FT) to "Now"
        )
        val done = fired[k] ?: -1                 // closest stage already handled
        var hit = -1
        for (i in stages.indices) if (d <= stages[i].first + lead) hit = i
        if (hit <= done) return null
        fired[k] = hit
        // don't say "in 2 miles" when we're already much closer (e.g. route just loaded): wait for the next stage
        if (hit < stages.size - 1 && d < stages[hit].first * 0.7) return null
        val s = steps[k]
        // entering a local detour: say it once, on the first prompt for its first step
        val detour = if (s.caution && !steps[k - 1].caution && detourSaid.add(k)) "Attention. Permit detour ahead. Follow road signs and the permit. " else ""
        return Prompt("$detour${stages[hit].second}. ${s.text}", hit == stages.size - 1)
    }

    // ---- geometry ----
    private fun project(pLat: Double, pLon: Double, i: Int): Pair<Double, Double> {
        val k = cos(Math.toRadians(pLat)) * R
        val ax = Math.toRadians(lon[i]) * k; val ay = Math.toRadians(lat[i]) * R
        val bx = Math.toRadians(lon[i + 1]) * k; val by = Math.toRadians(lat[i + 1]) * R
        val px = Math.toRadians(pLon) * k; val py = Math.toRadians(pLat) * R
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
        return Pair(hypot(px - (ax + t * dx), py - (ay + t * dy)), t)
    }

    companion object {
        const val R = 6371000.0
        const val MI = 1609.344
        const val FT = 0.3048
        const val HIGHWAY_MPS = 22.35     // 50 mph
        const val SPEECH_LEAD_S = 3.0     // a phrase takes ~3 s to say
        const val OFF_ROUTE_SNAPPED_M = 120.0   // ~400 ft from the real road
        const val OFF_ROUTE_LINE_M = 600.0      // ~0.4 mi from the planner's highway line
        const val OFF_ROUTE_ROUGH_M = 1500.0    // ~1 mile from a straight-line guess
        const val OFF_ROUTE_FIXES = 8           // ~4 s of bad fixes at 2 Hz

        fun dist(a1: Double, o1: Double, a2: Double, o2: Double): Double {
            val dLat = Math.toRadians(a2 - a1); val dLon = Math.toRadians(o2 - o1)
            val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a1)) * cos(Math.toRadians(a2)) * sin(dLon / 2).pow(2)
            return 2 * R * asin(sqrt(h))
        }

        /** Parses the JSON that the "Permit on map" page copies. */
        fun parse(json: String): Pair<String, List<Step>> {
            val o = JSONObject(json.trim())
            val title = listOf(o.optString("state"), o.optString("permit_no")).filter { it.isNotBlank() }.joinToString(" · ")
            val arr = o.getJSONArray("steps")
            val list = ArrayList<Step>()
            for (i in 0 until arr.length()) {
                val s = arr.getJSONObject(i)
                if (!s.has("lat") || !s.has("lon")) continue
                val via = ArrayList<Pair<Double, Double>>()
                s.optJSONArray("via")?.let { va ->
                    for (j in 0 until va.length()) { val p = va.getJSONArray(j); via += Pair(p.getDouble(0), p.getDouble(1)) }
                }
                val cum = s.optDouble("cum", Double.NaN).takeIf { !it.isNaN() }
                list += Step(s.optString("road"), s.optString("text"), s.getDouble("lat"), s.getDouble("lon"), via,
                    s.optBoolean("caution", false), cum, s.optBoolean("snapped", false),
                    s.optString("turn", ""), s.optBoolean("junction", false),
                    s.optBoolean("manual", false), s.optBoolean("line", false))
            }
            return Pair(title, list)
        }

        fun fmtDist(m: Double): String = when {
            m >= MI * 0.2 -> String.format(java.util.Locale.US, "%.1f mi", m / MI)
            else -> "${(m / FT / 10).roundToInt() * 10} ft"
        }
    }
}
