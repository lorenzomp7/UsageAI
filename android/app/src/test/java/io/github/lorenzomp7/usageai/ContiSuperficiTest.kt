package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/**
 * Quarta tornata, branch riquadro-widget (solo logica pura): scorciatoie (mod. 27), barra a segmenti (mod. 64),
 * mini-grafico (mod. 61) e più account (mod. 20 e 60).
 */
class ContiSuperficiTest {
    private val now: Instant = Instant.parse("2026-12-01T12:00:00Z")

    private fun win(provider: String, key: String, util: Double, label: String = "Settimana", note: String? = null) =
        UsageWindow(provider, "$provider:$key", label, util, null, null, note = note)

    // ---------- mod. 27: scorciatoie ----------

    @Test fun shortcutProvidersTakesTheThreeMostCritical() {
        val ws = listOf(
            win("claude", "five_hour", 40.0),
            win("claude", "seven_day", 95.0),
            win("codex", "primary", 70.0),
            win("gemini", "daily", 10.0),
            win("cursor", "month", 85.0),
            win("copilot", "premium", 20.0),
            // riga informativa al 100: non conta
            win("perplexity", "credits", 100.0, note = "3 crediti"),
        )
        assertEquals(listOf("claude", "cursor", "codex"), shortcutProviders(ws, now))
        assertEquals(listOf("claude", "cursor"), shortcutProviders(ws, now, max = 2))
        assertEquals(emptyList<String>(), shortcutProviders(ws, now, max = 0))
        assertEquals(emptyList<String>(), shortcutProviders(emptyList(), now))
        // Senza doppioni: due finestre di Claude in cima danno un solo Claude.
        assertEquals(listOf("claude", "codex"), shortcutProviders(listOf(ws[1], ws[0], ws[2]), now))
    }
    // ---------- mod. 64: barra a segmenti ----------

    private val green = 0xFF43A047.toInt()
    private val orange = 0xFFE68C14.toInt()
    private val red = 0xFFE53935.toInt()

    @Test fun liveSegmentsFollowTheThreshold() {
        assertEquals(listOf(80 to green, 10 to orange, 10 to red), liveSegments(80))
        assertEquals(listOf(90 to green, 10 to red), liveSegments(95))
        assertEquals(listOf(90 to green, 10 to red), liveSegments(90))
        assertEquals(listOf(90 to green, 10 to red), liveSegments(100))
        assertEquals(listOf(1 to green, 89 to orange, 10 to red), liveSegments(1))
        // Fuori da 1..100 si limita come la soglia salvata.
        assertEquals(liveSegments(1), liveSegments(0))
        assertEquals(liveSegments(100), liveSegments(250))
        for (t in -5..120) {
            val segs = liveSegments(t)
            assertEquals("soglia $t", 100, segs.sumOf { it.first })
            assertTrue("soglia $t", segs.all { it.first > 0 })
        }
    }

    @Test fun liveSignatureChangesWithPercentAndText() {
        val reset = now.plus(Duration.ofMinutes(65))
        val w = UsageWindow("claude", "claude:five_hour", "Sessione 5 ore", 82.0, reset, Duration.ofHours(5))
        val zone = java.time.ZoneOffset.UTC
        val base = liveSignature(w, now, zone)
        assertEquals(base, liveSignature(w.copy(), now, zone))
        assertFalse(base == liveSignature(w.copy(utilization = 83.0), now, zone))
        assertFalse(base == liveSignature(w.copy(label = "Sessione"), now, zone))
        assertFalse(base == liveSignature(w, now.plus(Duration.ofMinutes(10)), zone))
        assertTrue(base.contains("82%"))
    }
    // ---------- mod. 61: mini-grafico ----------

    @Test fun sparkSeriesNeedsThreePointsOfThePeriod() {
        val reset = now.plus(Duration.ofHours(2))
        val w = UsageWindow("claude", "claude:five_hour", "Sessione 5 ore", 63.0, reset, Duration.ofHours(5))
        val r = reset.epochSecond
        val t0 = now.minus(Duration.ofHours(2)).epochSecond
        val p1 = Punto(t0, w.key, 12.0, r)
        val p2 = Punto(t0 + 1800, w.key, 30.0, r)
        val p3 = Punto(now.epochSecond, w.key, 63.0, r)
        val old = Punto(now.minus(Duration.ofHours(4)).epochSecond, w.key, 99.0, r - 5 * 3600)   // periodo prima
        val other = Punto(t0 + 60, "codex:primary", 50.0, r)
        assertEquals(emptyList<Pair<Long, Double>>(), sparkSeries(listOf(p1, p2, old, other), w, now))
        // In disordine nel file: si ordinano per tempo.
        val series = sparkSeries(listOf(p3, old, p1, other, p2), w, now)
        assertEquals(listOf(t0 to 12.0, t0 + 1800 to 30.0, now.epochSecond to 63.0), series)
        // Range: dall'inizio del periodo (reset − durata) ad adesso.
        assertEquals(Pair(reset.minus(Duration.ofHours(5)).epochSecond, now.epochSecond), sparkRange(series, w, now))
        assertEquals("Andamento del periodo: da 12% a 63%", sparkDescription(series))
        // Senza durata: dal primo all'ultimo punto (ultimi 30 giorni).
        val noLen = w.copy(length = null)
        val s2 = sparkSeries(listOf(p1, p2, p3), noLen, now)
        assertEquals(3, s2.size)
        assertEquals(Pair(t0, now.epochSecond), sparkRange(s2, noLen, now))
        assertEquals(Pair(now.epochSecond, now.epochSecond), sparkRange(emptyList(), noLen, now))
        assertEquals("Andamento del periodo: da 13% a 64%",
            sparkDescription(listOf(1L to 12.5, 2L to 40.0, 3L to 63.5)))
    }
}
