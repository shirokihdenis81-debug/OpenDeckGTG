package com.sotfar.oslmap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class StateRulesTest {
    private val json = File("src/main/assets/state_rules.json").readText()

    private fun il(w: String, h: String, l: String, wt: String, from: String = "12/08/2026", to: String = "12/13/2026") =
        PermitInfo(state = "Illinois", stateCode = "IL", width = w, height = h, length = l, weight = wt, validFrom = from, validTo = to)

    @Test fun sizes() {
        assertEquals(126, StateRules.inches("10' 6\""))
        assertEquals(126, StateRules.inches("10'6\""))
        assertEquals(130, StateRules.inches("10' 10''"))
        assertEquals(162, StateRules.inches("13-06"))
        assertEquals(960, StateRules.inches("80'"))
        assertEquals(126, StateRules.inches("10ft 6in"))
        assertEquals(null, StateRules.inches("LEGAL"))
        assertEquals(95000, StateRules.pounds("95,000 lbs"))
    }

    // IL permit R39576020: 10' 0" wide, 13' 6" high, 95,000 lb -> 24/7 with a night escort, overweight spacing rule
    @Test fun illinoisTenFootLoad() {
        val r = StateRules.forPermit(json, il("10' 0\"", "13' 6\"", "80' 0\"", "95,000"))
        assertTrue(r.general.first().startsWith("Travel 24 hours"))
        assertTrue(r.general.any { it.startsWith("Overweight:") })
        assertTrue(r.general.none { it.startsWith("Cook County") })
        assertTrue(r.holidays.isEmpty())
    }

    // IL permit R39418380: 13' 6" wide -> daylight 7 days a week, Cook County expressway limits
    @Test fun illinoisWideLoad() {
        val r = StateRules.forPermit(json, il("13' 6\"", "13' 6\"", "80' 0\"", "", "11/21/2026", "11/25/2026"))
        assertTrue(r.general.first().contains("7 days a week"))
        assertTrue(r.general.any { it.startsWith("Cook County") })
        assertTrue(r.general.none { it.startsWith("One civilian escort") })
    }

    @Test fun illinoisFifteenFeetOverChristmas() {
        val r = StateRules.forPermit(json, il("15' 0\"", "13' 6\"", "80'", "95,000", "12/22/2026", "12/28/2026"))
        assertTrue(r.general.first().contains("Saturday until noon"))
        assertTrue(r.general.contains("One civilian escort required."))
        assertEquals(listOf("Christmas 2026: No travel from noon 12/24 until sunrise 12/26."), r.holidays)
    }

    @Test fun holidaysOnlyWhenTheyApply() {
        val small = PermitInfo(stateCode = "FL", width = "9' 0\"", height = "13' 6\"", length = "75'", validFrom = "12/24/2026", validTo = "12/26/2026")
        assertTrue(StateRules.forPermit(json, small).holidays.isEmpty())
        val wide = small.copy(width = "12' 0\"")
        assertEquals(1, StateRules.forPermit(json, wide).holidays.size)
        val oh = PermitInfo(state = "Ohio", width = "10'", height = "14'", length = "80'", validFrom = "12/30/2026", validTo = "01/03/2027")
        assertEquals(2, StateRules.forPermit(json, oh).holidays.size)   // Ohio New Year + Ohio Turnpike
        val noDates = PermitInfo(stateCode = "PA")
        assertTrue(StateRules.forPermit(json, noDates, LocalDate.of(2026, 12, 19)).holidays.size >= 2)
    }
}
