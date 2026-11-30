package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
            val t1 = now.plus(m(15))
            val (b, st2) = evaluate(listOf(week(0.0, r)), s, st, t1, utc)
            assertTrue(b.isEmpty())
            // stato invariato; si ricorda solo da quando dura il calo
            assertEquals("reset $resetOn", before.copy(dropSince = t1.toString()), st2.getValue("claude:seven_day"))
            val (c, st3) = evaluate(listOf(week(61.0, r)), s, st2, now.plus(m(30)), utc)
            assertTrue("nessun secondo avviso di ritmo (reset $resetOn): $c", c.isEmpty())
            val ws = st3.getValue("claude:seven_day")
            assertTrue(ws.paceNotified); assertTrue(ws.forecastNotified); assertEquals(61.0, ws.lastUtil!!, 0.0)
            assertNull(ws.dropSince)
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

    @Test fun zeroDifettosoPer15MinutiStatoFermo() {
        val s = AlertSettings(shortEnabled = false, thresholdsShort = emptyList(), longEnabled = false,
            thresholdsLong = emptyList(), paceEnabled = true, dailyEnabled = true, forecastEnabled = false,
            resetEnabled = true, unusedEnabled = true)
        val r = now.plus(Duration.ofDays(4))
        val (_, st0) = evaluate(listOf(week(60.0, r)), s, emptyMap(), now, utc)
        val before = st0.getValue("claude:seven_day")
        val t1 = now.plus(m(5))
        var st = st0
        for (t in listOf(t1, now.plus(m(20)))) {
            val (a, next) = evaluate(listOf(week(0.0, r)), s, st, t, utc)
            assertTrue(a.isEmpty())
            assertEquals(before.copy(dropSince = t1.toString()), next.getValue("claude:seven_day"))
            st = next
        }
        val (a, st2) = evaluate(listOf(week(60.0, r)), s, st, now.plus(m(25)), utc)
        assertTrue(a.isEmpty())
        assertNull(st2.getValue("claude:seven_day").dropSince); assertTrue(st2.getValue("claude:seven_day").paceNotified)
    }

    @Test fun caloVeroOltre60MinutiAccettato() {
        // Cambio di piano a metà periodo (es. Copilot 270/300 → 270/1500, stesso reset)
        val s = only(pace = true, unused = true)
        val r = now.plus(Duration.ofHours(10))   // settimana quasi finita: quota non usata possibile
        val (_, st0) = evaluate(listOf(week(90.0, r)), s, emptyMap(), now, utc)
        var st = st0 + ("claude:seven_day" to st0.getValue("claude:seven_day").copy(paceNotified = true))
        val t1 = now.plus(m(15))
        for (t in listOf(t1, t1.plus(m(30)), t1.plus(m(59)))) {
            val (a, next) = evaluate(listOf(week(18.0, r)), s, st, t, utc)
            assertTrue(a.isEmpty()); assertEquals(90.0, next.getValue("claude:seven_day").lastUtil!!, 0.0)
            st = next
        }
        val (a, st2) = evaluate(listOf(week(18.0, r)), s, st, t1.plus(m(60)), utc)
        assertEquals(listOf("claude:seven_day:unused"), a.map { it.key })
        val ws = st2.getValue("claude:seven_day")
        assertEquals(18.0, ws.lastUtil!!, 0.0); assertNull(ws.dropSince); assertFalse(ws.paceNotified)
        assertTrue(ws.unusedNotified)
    }

    @Test fun caloVeroRiarmaIlRitmo() {
        val s = only(pace = true)
        val r = now.plus(Duration.ofDays(4))   // 3 giorni passati su 7: ideale circa 43%
        val (a, st0) = evaluate(listOf(week(80.0, r)), s, emptyMap(), now, utc)
        assertEquals(listOf("claude:seven_day:pace"), a.map { it.key })
        var st = st0
        for (n in listOf(10L, 40L, 75L)) {   // 65 minuti di calo vero
            val (b, next) = evaluate(listOf(week(20.0, r)), s, st, now.plus(m(n)), utc)
            assertTrue(b.isEmpty()); st = next
        }
        assertEquals(20.0, st.getValue("claude:seven_day").lastUtil!!, 0.0)
        assertFalse(st.getValue("claude:seven_day").paceNotified)
        val (c, _) = evaluate(listOf(week(70.0, r)), s, st, now.plus(m(90)), utc)
        assertEquals(listOf("claude:seven_day:pace"), c.map { it.key })
    }

    @Test fun caloNellUltimaOraPrimaDelResetTieneLAvvisoDiReset() {
        // Il servizio azzera il consumo prima di aggiornare l'ora: nell'ultima ora il calo non si accetta
        val s = only(reset = true)
        val r = now.plus(Duration.ofHours(1))   // reset alle 13:00
        val (_, st0) = evaluate(listOf(session(95.0, r)), s, emptyMap(), r.minus(Duration.ofHours(2)), utc)
        var st = st0
        for (t in listOf(r.minus(m(90)), r.minus(m(40)), r.minus(m(20)))) {   // alle 12:40: 70 minuti di calo
            val (a, next) = evaluate(listOf(session(2.0, r)), s, st, t, utc)
            assertTrue(a.isEmpty()); assertEquals(95.0, next.getValue("claude:five_hour").lastUtil!!, 0.0)
            st = next
        }
        val (a, st2) = evaluate(listOf(session(3.0, r)), s, st, r.plus(m(2)), utc)
        assertEquals(listOf("claude:five_hour:reset"), a.map { it.key })
        assertNull(st2.getValue("claude:five_hour").dropSince)
    }

    @Test fun dropSinceSalvatoNelloStato() {
        val st = mapOf(
            "claude:seven_day" to WindowState(resetsAt = now.toString(), lastUtil = 60.0, dropSince = now.toString()),
            "claude:five_hour" to WindowState(lastUtil = 10.0),
        )
        assertEquals(st, stateFromJson(stateToJson(st)))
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
