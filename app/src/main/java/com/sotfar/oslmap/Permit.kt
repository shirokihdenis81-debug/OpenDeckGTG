package com.sotfar.oslmap

import org.json.JSONArray
import org.json.JSONObject

/** Permit details shown on the Permit tab (from the planner's .osl file). */
data class PermitInfo(
    val state: String = "",
    val stateCode: String = "",
    val permitNo: String = "",
    val validFrom: String = "",
    val validTo: String = "",
    val width: String = "",
    val height: String = "",
    val length: String = "",
    val weight: String = "",
    val totalMiles: String = "",
    val rules: List<String> = emptyList()
) {
    val title: String get() = listOf(state, permitNo).filter { it.isNotBlank() }.joinToString(" · ")
}

/** Everything the app keeps for one permit: the .osl file content. */
data class RouteFile(
    val info: PermitInfo,
    val steps: List<Step>,
    val truck: RoadSnap.Truck,
    val warnings: List<String>
) {
    fun toJson(): String {
        val arr = JSONArray()
        for (s in steps) {
            val via = JSONArray()
            s.via.forEach { via.put(JSONArray().put(r6(it.first)).put(r6(it.second))) }
            val o = JSONObject().put("road", s.road).put("text", s.text).put("lat", r6(s.lat)).put("lon", r6(s.lon))
                .put("via", via).put("caution", s.caution).put("snapped", s.snapped).put("turn", s.turn).put("junction", s.junction)
                .put("manual", s.manual).put("line", s.line)
            s.cum?.let { o.put("cum", it) }
            arr.put(o)
        }
        val i = info
        return JSONObject().put("format", "osl").put("version", 2)
            .put("state", i.state).put("state_code", i.stateCode).put("permit_no", i.permitNo)
            .put("valid_from", i.validFrom).put("valid_to", i.validTo)
            .put("width", i.width).put("height", i.height).put("length", i.length).put("weight", i.weight)
            .put("total_miles", i.totalMiles).put("rules", JSONArray(i.rules))
            .put("truck_w_m", truck.widthM).put("truck_h_m", truck.heightM).put("truck_l_m", truck.lengthM)
            .put("warnings", JSONArray(warnings))
            .put("steps", arr).toString()
    }

    companion object {
        private fun r6(v: Double) = Math.round(v * 1e6) / 1e6

        /** Reads a .osl file (or the planner's clipboard copy, which is the same JSON). */
        fun parse(text: String): RouteFile {
            val o = JSONObject(text.trim())
            val (_, steps) = NavEngine.parse(text)
            val rules = o.optJSONArray("rules")?.let { a -> List(a.length()) { a.optString(it) } }?.filter { it.isNotBlank() } ?: emptyList()
            fun str(k: String) = o.opt(k)?.let { if (it == JSONObject.NULL) "" else it.toString() } ?: ""
            val info = PermitInfo(str("state"), str("state_code"), str("permit_no"), str("valid_from"), str("valid_to"),
                str("width"), str("height"), str("length"), str("weight"), str("total_miles"), rules)
            val truck = RoadSnap.Truck(
                o.optDouble("truck_w_m", Double.NaN).takeIf { !it.isNaN() } ?: RoadSnap.feetToM(info.width) ?: 2.6,
                o.optDouble("truck_h_m", Double.NaN).takeIf { !it.isNaN() } ?: RoadSnap.feetToM(info.height) ?: 4.1,
                o.optDouble("truck_l_m", Double.NaN).takeIf { !it.isNaN() } ?: RoadSnap.feetToM(info.length) ?: 22.0)
            val warn = o.optJSONArray("warnings")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
            return RouteFile(info, steps, truck, warn)
        }
    }
}

/** Road numbers and maneuver words, shared by the road matcher and the screen. */
object Roads {
    // two-letter words that are not road prefixes ("in 2 miles", "MP 181", "No. 5")
    private val NOT_ROADS = setOf("NO", "IN", "AT", "TO", "OF", "MP", "MM", "MI", "FT", "AM", "PM", "BY")
    private val ROAD = Regex("""\b(INTERSTATE|IH|I|U\.?S\.?|STATE HIGHWAY|LOOP|SPUR|[A-Z]{2})[- ]?(\d{1,4})([A-Z]?)\b""")

    /**
     * Every road number in a text, normalized so different spellings match:
     * "I-25", "IH25", "I 25" -> "I25"; "US-287", "US 287" -> "US287";
     * state and local roads ("SH42", "TX 42", "CO-14", "Loop 281", "SL281", "LA 3132") -> "S42", "S14", "S281", "S3132".
     */
    fun ids(text: String): Set<String> {
        val out = LinkedHashSet<String>()
        for (m in ROAD.findAll(text.uppercase())) {
            val p = m.groupValues[1].replace(".", ""); val n = m.groupValues[2].trimStart('0').ifEmpty { "0" }   // TX writes IH0040, US0287
            if (p in NOT_ROADS) continue
            val cls = when (p) { "I", "IH", "INTERSTATE" -> "I"; "US" -> "US"; else -> "S" }
            out += cls + n
        }
        return out
    }

    /** "Take Exit 217B to I-270" -> ["217B"] */
    fun exits(text: String): Set<String> =
        Regex("""\bEXIT\s*#?\s*(\d{1,3}[A-Z]?)\b""").findAll(text.uppercase()).map { it.groupValues[1] }.toSet()

    /** Arrow kind from the permit wording, when the road server gave none. */
    fun turnFromText(t: String): String {
        val s = t.lowercase()
        return when {
            "u-turn" in s || "u turn" in s -> "uturn"
            "roundabout" in s -> "roundabout"
            "exit" in s && "left" in s -> "exit_left"
            "exit" in s || "ramp" in s -> "exit_right"
            "sharp left" in s -> "sharp_left"
            "sharp right" in s -> "sharp_right"
            "bear left" in s || "keep left" in s || "slight left" in s -> "slight_left"
            "bear right" in s || "keep right" in s || "slight right" in s -> "slight_right"
            "left" in s -> "left"
            "right" in s -> "right"
            "merge" in s -> "merge"
            else -> "straight"
        }
    }

    /** Valhalla maneuver type number -> arrow kind. */
    fun turnFromValhalla(type: Int): String = when (type) {
        9, 23, 37 -> "slight_right"
        2, 5, 10 -> "right"
        11 -> "sharp_right"
        12, 13 -> "uturn"
        14 -> "sharp_left"
        3, 6, 15 -> "left"
        16, 24, 38 -> "slight_left"
        18, 20 -> "exit_right"
        19, 21 -> "exit_left"
        26, 27 -> "roundabout"
        25 -> "merge"
        else -> "straight"
    }
}
