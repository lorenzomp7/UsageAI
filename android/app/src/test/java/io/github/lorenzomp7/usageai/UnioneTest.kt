package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * Difetti d'integrazione trovati dal QA dopo l'unione dei 4 branch (previsione, avvisi di reset, widget,
 * barra di stato). Stessi casi di test_unione.py (la barra di stato c'è solo su Windows).
 */
class UnioneTest {
    private val now: Instant = Instant.parse("2026-11-27T12:00:00Z")
    private val utc = ZoneOffset.UTC

    private fun week(u: Double, r: Instant?) =
        UsageWindow("claude", "claude:seven_day", "Settimana", u, r, Duration.ofDays(7))

    private fun session(u: Double, r: Instant?) =
        UsageWindow("claude", "claude:five_hour", "Sessione 5 ore", u, r, Duration.ofHours(5))

    private fun only(
        forecast: Boolean = false, pace: Boolean = false, reset: Boolean = false, daily: Boolean = false,
        unused: Boolean = false,
    ) = AlertSettings(
        shortEnabled = false, thresholdsShort = emptyList(), longEnabled = false, thresholdsLong = emptyList(),
        paceEnabled = pace, dailyEnabled = daily, forecastEnabled = forecast, resetEnabled = reset,
        unusedEnabled = unused,
    )

    private fun m(n: Long): Duration = Duration.ofMinutes(n)

    // ---------- 3. risposta difettosa allo 0% prima del reset (mod. 1/54 + mod. 4) ----------

    @Test fun zeroDifettosoNonRiarmaIlRitmo() {
        for (resetOn in listOf(false, true)) {
            val s = only(forecast = true, pace = true, reset = resetOn)
            val r = now.plus(Duration.ofDays(4))
            val (a, st) = evaluate(listOf(week(60.0, r)), s, emptyMap(), now, utc)
            assertEquals(listOf("claude:seven_day:forecast"), a.map { it.key })
            val before = st.getValue("claude:seven_day")
            val (b, st2) = evaluate(listOf(week(0.0, r)), s, st, now.plus(m(15)), utc)
            assertTrue(b.isEmpty())
            assertEquals("stato invariato (reset $resetOn)", before, st2.getValue("claude:seven_day"))
            val (c, st3) = evaluate(listOf(week(61.0, r)), s, st2, now.plus(m(30)), utc)
            assertTrue("nessun secondo avviso di ritmo (reset $resetOn): $c", c.isEmpty())
            val ws = st3.getValue("claude:seven_day")
            assertTrue(ws.paceNotified); assertTrue(ws.forecastNotified); assertEquals(61.0, ws.lastUtil!!, 0.0)
        }
    }

    @Test fun zeroDifettosoNonFaRipartireLaQuotaDiOggi() {
        val s = only(daily = true)
        val r = now.plus(Duration.ofDays(4))
        val (a, st) = evaluate(listOf(week(50.0, r)), s, emptyMap(), now, utc)
        assertTrue(a.isEmpty()); assertEquals(50.0, st.getValue("claude:seven_day").dayStart!!, 0.0)
        val (b, st2) = evaluate(listOf(week(0.0, r)), s, st, now.plus(m(15)), utc)
        assertTrue(b.isEmpty()); assertEquals(50.0, st2.getValue("claude:seven_day").dayStart!!, 0.0)
        val (c, st3) = evaluate(listOf(week(52.0, r)), s, st2, now.plus(m(30)), utc)
        assertTrue(c.isEmpty()); assertEquals(50.0, st3.getValue("claude:seven_day").dayStart!!, 0.0)
    }

    @Test fun caloPiccoloEFinestraNuovaAggiornanoLoStato() {
        val s = only(pace = true)
        val r = now.plus(Duration.ofDays(4))
        val (_, st) = evaluate(listOf(week(60.0, r)), s, emptyMap(), now, utc)
        val (_, st2) = evaluate(listOf(week(40.0, r)), s, st, now.plus(m(15)), utc)
        assertEquals(40.0, st2.getValue("claude:seven_day").lastUtil!!, 0.0)
        val (_, st3) = evaluate(listOf(week(0.0, r.plus(Duration.ofDays(7)))), s, st2, now.plus(m(30)), utc)
        assertEquals(0.0, st3.getValue("claude:seven_day").lastUtil!!, 0.0)
        assertFalse(st3.getValue("claude:seven_day").paceNotified)
    }

    // ---------- 4. quota non usata solo se la finestra non finisce prima del reset (mod. 5 + mod. 1) ----------

    @Test fun quotaNonUsataNoConPrevisioneDelServizioCheFinisce() {
        val s = only(unused = true)
        val reset = now.plus(Duration.ofHours(10))
        val out = week(35.0, reset).copy(vendorRunsOutAt = now.plus(Duration.ofHours(5)))   // Claude: finisci fra 5 ore
        val (a, st) = evaluate(listOf(out), s, emptyMap(), now, utc)
        assertTrue(a.isEmpty()); assertFalse(st.getValue("claude:seven_day").unusedNotified)
        // previsione di Claude «arrivi al reset con il 50%»: l'avviso arriva
        val calm = week(35.0, reset).copy(vendorAtReset = 50.0)
        val (b, _) = evaluate(listOf(calm), s, emptyMap(), now, utc)
        assertEquals(listOf("claude:seven_day:unused"), b.map { it.key })
    }

    @Test fun quotaNonUsataNoConPrevisionePropriaCheFinisce() {
        // Sessione al 45% a 50 minuti dal reset, ma al ritmo degli ultimi 25 minuti finisce prima: niente avviso.
        val s = only(unused = true)
        val reset = now.plus(m(50))
        val t0 = now.minus(m(25))
        val (a, st) = evaluate(listOf(session(5.0, reset)), s, emptyMap(), t0, utc)   // 75 minuti dal reset
        assertTrue(a.isEmpty())
        val ws0 = st.getValue("claude:five_hour")
        val ws = ws0.copy(samples = addSample(ws0.samples, now, 45.0, false))   // come fa evaluate
        val f = forecast(enrichWindow(session(45.0, reset), ws, 7, now, utc), now, utc)
        assertNotNull(f)
        assertEquals(ForecastBasis.RECENT, f!!.basis)
        assertTrue(f.runsOutAt != null && f.runsOutAt!!.isBefore(reset))
        val (b, st2) = evaluate(listOf(session(45.0, reset)), s, st, now, utc)
        assertTrue("$b", b.isEmpty()); assertFalse(st2.getValue("claude:five_hour").unusedNotified)
        // stesso punto senza storico (ritmo medio: circa il 54% al reset): l'avviso arriva
        val (c, _) = evaluate(listOf(session(45.0, reset)), s, emptyMap(), now, utc)
        assertEquals(listOf("claude:five_hour:unused"), c.map { it.key })
    }
}
