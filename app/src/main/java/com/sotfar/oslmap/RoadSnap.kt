package com.sotfar.oslmap

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

/**
 * Ties the permit route to real roads (OpenStreetMap) with the Valhalla routing engine
 * and puts every maneuver point ON its real junction.
 *
 * 1. One truck route through all permit points in order (interior points are "through",
 *    so Valhalla returns one continuous road line plus its own list of maneuvers).
 * 2. For each permit step we look for Valhalla's maneuver near the permit point that
 *    matches the permit: same exit number ("Exit 217B") and/or the road we turn onto
 *    (road numbers from both texts, e.g. I-25 -> I-270). That maneuver's start IS the junction.
 * 3. The step point moves there, its arrow comes from the maneuver type, and the road line
 *    between two junctions becomes the step's geometry.
 *
 * Needs internet once; the result is saved and works offline afterwards.
 * Public server: valhalla1.openstreetmap.de (FOSSGIS, free fair use; for a released app run your own).
 */
object RoadSnap {

    var server = "https://valhalla1.openstreetmap.de/route"
    private const val MAX_LOCATIONS = 20          // public server limit per request
    private const val SEARCH_M = 8000.0           // look for the junction within ~5 mi of the permit point

    data class Truck(val widthM: Double = 2.6, val heightM: Double = 4.1, val lengthM: Double = 22.0)
    data class Result(val steps: List<Step>, val warnings: List<String>)

    /** One Valhalla maneuver: type, where it starts on the road line, road numbers and exit numbers it mentions. */
    class Man(val type: Int, val idx: Int, val names: Set<String>, val exits: Set<String>)

    /** Blocking: call from a background thread. */
    fun snap(steps: List<Step>, truck: Truck): Result {
        // ---- 1. one road line through all points, in chunks of 20 ----
        val shape = ArrayList<Pair<Double, Double>>()
        val mans = ArrayList<Man>()
        var start = 0
        while (start < steps.size - 1) {
            val end = minOf(start + MAX_LOCATIONS - 1, steps.size - 1)
            val (shp, mm) = request(steps.subList(start, end + 1), truck)
            val offset = if (shape.isEmpty()) 0 else shape.size - 1
            shape.addAll(if (shape.isEmpty()) shp else shp.drop(1))
            mm.forEach { mans += Man(it.type, it.idx + offset, it.names, it.exits) }
            start = end
        }
        return build(steps, shape, mans)
    }

    /** Matching + rebuilding, separated from the network so it can be tested. */
    fun build(steps: List<Step>, shape: List<Pair<Double, Double>>, mans: List<Man>): Result {
        val cum = DoubleArray(shape.size)
        for (i in 1 until shape.size) cum[i] = cum[i - 1] + NavEngine.dist(shape[i - 1].first, shape[i - 1].second, shape[i].first, shape[i].second)

        // ---- 2. find each step's junction ----
        val warnings = ArrayList<String>()
        val at = IntArray(steps.size)
        val turn = Array(steps.size) { "" }
        val onJunction = BooleanArray(steps.size)
        at[0] = 0; at[steps.size - 1] = shape.size - 1
        var prev = 0
        for (k in 1 until steps.size - 1) {
            val s = steps[k]
            val approx = nearestIndex(shape, s.lat, s.lon, prev)
            if (s.manual) {                                     // placed by the driver: keep it exactly there
                at[k] = approx; turn[k] = Roads.turnFromText(s.text); onJunction[k] = true; prev = approx; continue
            }
            val wantRoads = (Roads.ids(steps[k + 1].road) + Roads.ids(s.text)) - Roads.ids(s.road)
            val wantExits = Roads.exits(s.text)
            var best: Man? = null; var bestScore = 0.0
            for (m in mans) {
                if (m.idx < prev) continue
                val gap = abs(cum[m.idx] - cum[approx])
                if (gap > SEARCH_M) continue
                var score = 0.0
                if (wantExits.isNotEmpty() && m.exits.any { it in wantExits }) score += 3.0
                if (m.names.any { it in wantRoads }) score += 2.0
                if (score == 0.0) continue                       // must match an exit number or a road number
                score -= gap / SEARCH_M                          // prefer the closest
                if (m.type in setOf(7, 8, 22)) score -= 0.3      // "continue" is weaker than a real turn/exit
                if (score > bestScore) { bestScore = score; best = m }
            }
            if (best != null) {
                at[k] = best.idx; turn[k] = Roads.turnFromValhalla(best.type); onJunction[k] = true
            } else {
                at[k] = approx; turn[k] = Roads.turnFromText(s.text)
                warnings += "Step ${k + 1} (${s.road}): junction not confirmed on the map — follow signs"
            }
            prev = at[k]
        }

        // ---- 3. rebuild steps on the road line ----
        val out = ArrayList<Step>(steps.size)
        for (k in steps.indices) {
            val p = shape[at[k]]
            val via = if (k == 0) emptyList() else thin(shape.subList(at[k - 1] + 1, maxOf(at[k - 1] + 1, at[k])))
            val man = steps[k].manual
            out += steps[k].copy(lat = if (man) steps[k].lat else p.first, lon = if (man) steps[k].lon else p.second,
                via = via, snapped = k > 0, line = false,
                turn = when (k) { 0 -> "start"; steps.size - 1 -> "finish"; else -> turn[k].ifBlank { Roads.turnFromText(steps[k].text) } },
                junction = onJunction[k])
            if (k > 0) checkLeg(steps, k, cum[at[k]] - cum[at[k - 1]])?.let { warnings += it }
        }
        return Result(out, warnings)
    }

    private fun nearestIndex(shape: List<Pair<Double, Double>>, lat: Double, lon: Double, from: Int): Int {
        var bi = from; var bd = Double.MAX_VALUE
        for (i in from until shape.size) {
            val d = NavEngine.dist(lat, lon, shape[i].first, shape[i].second)
            if (d < bd) { bd = d; bi = i }
        }
        return bi
    }

    /** Compare leg length with the permit's mileage, when the permit gives miles. */
    private fun checkLeg(steps: List<Step>, k: Int, meters: Double): String? {
        val a = steps[k - 1].cum ?: return null
        val b = steps[k].cum ?: return null
        val permitMi = b - a
        val roadMi = meters / NavEngine.MI
        return if (roadMi > permitMi * 1.3 + 1.5 || roadMi < permitMi * 0.6 - 1.5)
            "Step ${k + 1} (${steps[k].road}): road ${"%.1f".format(roadMi)} mi vs permit ${"%.1f".format(permitMi)} mi — check this leg"
        else null
    }

    private fun request(part: List<Step>, truck: Truck): Pair<List<Pair<Double, Double>>, List<Man>> {
        val locs = JSONArray()
        part.forEachIndexed { i, s ->
            locs.put(JSONObject().put("lat", s.lat).put("lon", s.lon)
                .put("type", if (i == 0 || i == part.size - 1) "break" else "through")
                .put("radius", if (s.manual) 40 else 200))
        }
        val body = JSONObject()
            .put("locations", locs)
            .put("costing", "truck")
            .put("costing_options", JSONObject().put("truck", JSONObject()
                .put("width", truck.widthM).put("height", truck.heightM).put("length", truck.lengthM)))
            .put("directions_options", JSONObject().put("units", "miles"))
            .put("directions_type", "maneuvers")

        val c = URL(server).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 15000; c.readTimeout = 90000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("User-Agent", "OSLMap/0.9 (Sotfar LLC)")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        if (code !in 200..299) throw IllegalStateException("Road server error $code: ${text.take(200)}")

        val legs = JSONObject(text).getJSONObject("trip").getJSONArray("legs")
        val shape = ArrayList<Pair<Double, Double>>()
        val mans = ArrayList<Man>()
        for (li in 0 until legs.length()) {
            val leg = legs.getJSONObject(li)
            val pts = decode6(leg.getString("shape"))
            val offset = if (shape.isEmpty()) 0 else shape.size - 1
            shape.addAll(if (shape.isEmpty()) pts else pts.drop(1))
            val ma = leg.optJSONArray("maneuvers") ?: continue
            for (j in 0 until ma.length()) {
                val m = ma.getJSONObject(j)
                val words = StringBuilder()
                for (key in listOf("street_names", "begin_street_names")) m.optJSONArray(key)?.let { a -> for (x in 0 until a.length()) words.append(' ').append(a.optString(x)) }
                val sign = m.optJSONObject("sign")
                val exits = HashSet<String>()
                sign?.optJSONArray("exit_number_elements")?.let { a -> for (x in 0 until a.length()) exits += a.getJSONObject(x).optString("text").uppercase() }
                for (key in listOf("exit_branch_elements", "exit_toward_elements"))
                    sign?.optJSONArray(key)?.let { a -> for (x in 0 until a.length()) words.append(' ').append(a.getJSONObject(x).optString("text")) }
                mans += Man(m.optInt("type"), m.optInt("begin_shape_index") + offset, Roads.ids(words.toString()), exits)
            }
        }
        return Pair(shape, mans)
    }

    /** Valhalla encoded polyline, precision 6. */
    fun decode6(s: String): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        var i = 0; var lat = 0L; var lon = 0L
        while (i < s.length) {
            var shift = 0; var res = 0L; var b: Int
            do { b = s[i++].code - 63; res = res or ((b and 0x1f).toLong() shl shift); shift += 5 } while (b >= 0x20)
            lat += if (res and 1L != 0L) (res shr 1).inv() else res shr 1
            shift = 0; res = 0L
            do { b = s[i++].code - 63; res = res or ((b and 0x1f).toLong() shl shift); shift += 5 } while (b >= 0x20)
            lon += if (res and 1L != 0L) (res shr 1).inv() else res shr 1
            out += Pair(lat / 1e6, lon / 1e6)
        }
        return out
    }

    /** Drop points closer than ~15 m to the previous kept point (keeps curves, saves memory). */
    private fun thin(p: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
        if (p.size < 3) return p
        val out = arrayListOf(p[0])
        for (i in 1 until p.size) {
            val q = out.last()
            if (abs(p[i].first - q.first) + abs(p[i].second - q.second) > 0.00015) out += p[i]
        }
        return out
    }

    /** "10' 6\"" or "14'" or "75'" -> meters; null if not a size. */
    fun feetToM(s: String?): Double? {
        if (s.isNullOrBlank()) return null
        val m = Regex("""(\d+)\s*'\s*(?:(\d+)\s*")?""").find(s) ?: return null
        val ft = m.groupValues[1].toDouble() + (m.groupValues[2].toDoubleOrNull() ?: 0.0) / 12
        return ft * NavEngine.FT
    }
}
