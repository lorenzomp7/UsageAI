package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** Mod. 40: segno tratteggiato del ritmo costante sulle barre. */
class PaceBarTest {
    private val now: Instant = Instant.parse("2026-11-18T00:00:00Z")

    private fun week(util: Double, length: Duration? = Duration.ofDays(7)): UsageWindow =
        UsageWindow("claude", "claude:seven_day", "Settimana", util, now.plus(Duration.ofDays(5)), length)

    @Test fun halfWeekAfterTwoDays() {
        val m: Double = paceMarker(week(50.0), now, ZoneOffset.UTC)!!
        assertEquals(200.0 / 7.0, m, 1e-9)   // 28,57
        assertEquals(29, roundPct(m))
        val p: BarParts = barParts(50.0, m)
        assertEquals(200.0 / 7.0, p.fill, 1e-9)
        assertEquals(50.0 - 200.0 / 7.0, p.over, 1e-9)   // 21,43
    }

    @Test fun belowMarkerNothingOver() {
        assertEquals(BarParts(10.0, 0.0), barParts(10.0, 28.0))
        assertEquals(BarParts(40.0, 0.0), barParts(40.0, null))
    }

    @Test fun overHundred() {
        val p: BarParts = barParts(120.0, 30.0)
        assertEquals(30.0, p.fill, 0.0)
        assertEquals(70.0, p.over, 0.0)
        assertEquals(BarParts(0.0, 0.0), barParts(-5.0, 30.0))
    }

    @Test fun noMarkerWithoutLengthOrForInfoRows() {
        assertNull(paceMarker(week(50.0, null), now, ZoneOffset.UTC))
        assertNull(paceMarker(week(50.0).copy(resetsAt = null), now, ZoneOffset.UTC))
        assertNull(paceMarker(week(50.0).copy(note = "crediti"), now, ZoneOffset.UTC))
    }

    @Test fun accessibilityTextDoesNotRepeatPercentage() {
        assertEquals("ritmo costante 29%, in deficit di 21%", BarParts.describe(50.0, 200.0 / 7.0))
        assertEquals("ritmo costante 50%, in riserva di 20%", BarParts.describe(30.0, 50.0))
        assertEquals("ritmo costante 50%, in linea", BarParts.describe(51.0, 50.0))
        assertNull(BarParts.describe(50.0, null))
    }

    @Test fun colors() {
        assertEquals(0xFF2EA043.toInt(), barColor(59.9))
        assertEquals(0xFFE68C14.toInt(), barColor(60.0))
        assertEquals(0xFFD2322D.toInt(), barColor(85.0))
        assertEquals(0xFF1D682B.toInt(), darker(0xFF2EA043.toInt()))   // 46, 160, 67 × 0,65 = 29, 104, 43
    }
}
