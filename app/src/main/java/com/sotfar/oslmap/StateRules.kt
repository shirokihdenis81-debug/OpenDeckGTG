package com.sotfar.oslmap

import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * State requirements that are not printed on the permit itself, from assets/state_rules.json:
 * - general provisions of a state (Illinois form OPER 993), picked by the permit's size and weight;
 * - holiday travel restrictions that fall inside the permit's valid dates.
 */
object StateRules {
    data class Size(val w: Int?, val h: Int?, val l: Int?, val gw: Int?)

    data class Result(val title: String, val general: List<String>, val holidays: List<String>) {
        val isEmpty get() = general.isEmpty() && holidays.isEmpty()
    }

    private val US = DateTimeFormatter.ofPattern("M/d/yyyy")

    /** "10' 6\"", "10'6\"", "10-06", "10' 10''", "80'", "13.5 ft" -> inches; "LEGAL", "NA", "" -> null */
    fun inches(s: String?): Int? {
        val t = s?.trim()?.uppercase() ?: return null
        if (t.isEmpty() || t.startsWith("LEGAL") || t == "NA" || t == "N/A") return null
        Regex("""(\d+)\s*'\s*(?:(\d+(?:\.\d+)?)\s*(?:"|''|IN)?)?""").find(t)?.let {
            return (it.groupValues[1].toInt() * 12 + (it.groupValues[2].toDoubleOrNull() ?: 0.0)).toInt()
        }
        Regex("""^(\d{1,3})-(\d{1,2})$""").find(t)?.let { return it.groupValues[1].toInt() * 12 + it.groupValues[2].toInt() }
        Regex("""(\d+)\s*(?:FT|FEET)\.?\s*(\d+(?:\.\d+)?)\s*(?:IN|INCH)""").find(t)?.let { return (it.groupValues[1].toInt() * 12 + it.groupValues[2].toDouble()).toInt() }
        Regex("""(\d+(?:\.\d+)?)\s*(?:FT|FEET)""").find(t)?.let { return Math.round(it.groupValues[1].toDouble() * 12).toInt() }
        return null
    }

    /** "95,000", "101000 lbs" -> 95000; "LEGAL" -> null */
    fun pounds(s: String?): Int? {
        val t = s?.replace(",", "")?.trim() ?: return null
        return Regex("""(\d{4,7})""").find(t)?.groupValues?.get(1)?.toIntOrNull()
    }

    fun date(s: String?): LocalDate? = try {
        Regex("""(\d{1,2}/\d{1,2}/\d{4})""").find(s ?: "")?.let { LocalDate.parse(it.groupValues[1], US) }
    } catch (e: Exception) { null }

    fun sizeOf(i: PermitInfo) = Size(inches(i.width), inches(i.height), inches(i.length), pounds(i.weight))

    private fun value(s: Size, k: String) = when (k) { "w" -> s.w; "h" -> s.h; "l" -> s.l; "gw" -> s.gw; else -> null }

    /** A rule applies when one of its "over" sizes (or "count" of them) is exceeded and every "upTo" size is not. */
    fun applies(r: JSONObject, s: Size): Boolean {
        r.optJSONObject("over")?.let { o ->
            val over = o.keys().asSequence().count { k -> (value(s, k) ?: 0) > o.getInt(k) }
            if (over < r.optInt("count", 1)) return false
        }
        r.optJSONObject("upTo")?.let { u ->
            if (u.keys().asSequence().any { k -> (value(s, k) ?: 0) > u.getInt(k) }) return false
        }
        return true
    }

    /**
     * Requirements for one permit. [today] is used when the permit has no valid dates:
     * then holidays in the next 30 days are shown.
     */
    fun forPermit(json: String, i: PermitInfo, today: LocalDate = LocalDate.now()): Result {
        val code = i.stateCode.trim().uppercase().ifEmpty { codeFromName(i.state) }
        if (code.isEmpty()) return Result("", emptyList(), emptyList())
        val root = JSONObject(json)
        val size = sizeOf(i)
        val general = ArrayList<String>()
        var title = ""
        root.optJSONObject("general")?.optJSONObject(code)?.let { g ->
            title = g.optString("title")
            val used = HashSet<String>()
            val rules = g.getJSONArray("rules")
            for (n in 0 until rules.length()) {
                val r = rules.getJSONObject(n)
                val grp = r.optString("group")
                if (grp.isNotEmpty() && grp in used) continue
                if (!applies(r, size)) continue
                if (grp.isNotEmpty()) used += grp
                general += r.getString("text")
            }
        }
        val from = date(i.validFrom) ?: date(i.validTo) ?: today
        val to = date(i.validTo) ?: from.plusDays(if (date(i.validFrom) == null) 30 else 0)
        val holidays = ArrayList<String>()
        root.optJSONArray("holidays")?.let { a ->
            for (n in 0 until a.length()) {
                val h = a.getJSONObject(n)
                if (h.getString("state") != code) continue
                val hf = LocalDate.parse(h.getString("from")); val ht = LocalDate.parse(h.getString("to"))
                if (ht < from || hf > to) continue
                if (h.has("over") && !applies(h, size)) continue
                holidays += "${h.getString("name")}: ${h.getString("text")}"
            }
        }
        return Result(title, general, holidays)
    }

    private val NAMES = mapOf(
        "ALABAMA" to "AL", "ALASKA" to "AK", "ARIZONA" to "AZ", "ARKANSAS" to "AR", "CALIFORNIA" to "CA", "COLORADO" to "CO",
        "CONNECTICUT" to "CT", "DELAWARE" to "DE", "DISTRICT OF COLUMBIA" to "DC", "FLORIDA" to "FL", "GEORGIA" to "GA",
        "HAWAII" to "HI", "IDAHO" to "ID", "ILLINOIS" to "IL", "INDIANA" to "IN", "IOWA" to "IA", "KANSAS" to "KS",
        "KENTUCKY" to "KY", "LOUISIANA" to "LA", "MAINE" to "ME", "MARYLAND" to "MD", "MASSACHUSETTS" to "MA",
        "MICHIGAN" to "MI", "MINNESOTA" to "MN", "MISSISSIPPI" to "MS", "MISSOURI" to "MO", "MONTANA" to "MT",
        "NEBRASKA" to "NE", "NEVADA" to "NV", "NEW HAMPSHIRE" to "NH", "NEW JERSEY" to "NJ", "NEW MEXICO" to "NM",
        "NEW YORK" to "NY", "NORTH CAROLINA" to "NC", "NORTH DAKOTA" to "ND", "OHIO" to "OH", "OKLAHOMA" to "OK",
        "OREGON" to "OR", "PENNSYLVANIA" to "PA", "RHODE ISLAND" to "RI", "SOUTH CAROLINA" to "SC", "SOUTH DAKOTA" to "SD",
        "TENNESSEE" to "TN", "TEXAS" to "TX", "UTAH" to "UT", "VERMONT" to "VT", "VIRGINIA" to "VA", "WASHINGTON" to "WA",
        "WEST VIRGINIA" to "WV", "WISCONSIN" to "WI", "WYOMING" to "WY")

    fun codeFromName(name: String): String = NAMES[name.trim().uppercase()] ?: ""
}
