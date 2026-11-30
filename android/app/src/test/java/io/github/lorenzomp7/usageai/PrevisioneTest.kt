package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Mod. 1 (previsione di esaurimento), 56 (previsione di Claude) e 6 (finestra più critica). Come windows/tests/test_previsione.py. */
class PrevisioneTest {
    private val now: Instant = Instant.parse("2026-11-27T12:00:00Z")   // venerdì
    private val utc: ZoneId = ZoneOffset.UTC
    private val week7: Duration = Duration.ofDays(7)
    private val five: Duration = Duration.ofHours(5)

    private fun week(util: Double, reset: Instant?, provider: String = "claude"): UsageWindow =
        UsageWindow(provider, "$provider:seven_day", "Settimana", util, reset, week7)

    private fun session(util: Double, reset: Instant?, provider: String = "claude"): UsageWindow =
        UsageWindow(provider, "$provider:five_hour", "Sessione 5 ore", util, reset, five)

    private fun forecastAlerts(a: List<Alert>): List<Alert> = a.filter { it.key.endsWith(":forecast") }

    // ---------- previsione (mod. 1) ----------

    @Test fun weekRunsOutBeforeReset() {
        val w = week(30.0, now.plus(Duration.ofDays(5)))
        val f = forecast(w, now)!!
        assertEquals(105.0, f.atReset!!, 1e-9)
        assertEquals(Instant.parse("2026-12-02T04:00:00Z"), f.runsOutAt)
        assertFalse(f.exhausted)
        assertEquals(ForecastSource.OWN, f.source)
        assertEquals("Al ritmo attuale finisci mer verso le 04:00, prima del reset di mer 12:00", forecastText(w, now, utc))
        assertEquals("Finisci mer 04:00, prima del reset", forecastShort(w, now, utc))
    }

    @Test fun weekArrivesAtReset() {
        val w = week(10.0, now.plus(Duration.ofDays(4)))
        val f = forecast(w, now)!!
        assertNull(f.runsOutAt)
        assertEquals(70.0 / 3.0, f.atReset!!, 1e-9)
        assertEquals("Al ritmo attuale arrivi al reset di mar 12:00 con circa il 23%: nessun problema", forecastText(w, now, utc))
        assertEquals("Arrivi al reset con circa il 23%", forecastShort(w, now, utc))
    }

    @Test fun noForecastAtTheStart() {
        // passate 12 ore: meno del 10% della settimana (16,8 ore)
        val early = week(5.0, now.plus(Duration.ofDays(6)).plus(Duration.ofHours(12)))
        assertNull(forecast(early, now))
        assertNull(forecastText(early, now, utc))
        // sessione: niente previsione nei primi 15 minuti
        assertNull(forecast(session(30.0, now.plus(Duration.ofMinutes(290))), now))
        assertNotNull(forecast(session(30.0, now.plus(Duration.ofMinutes(280))), now))
    }

    @Test fun noForecastWithoutResetOrForInfoRows() {
        assertNull(forecast(week(50.0, null), now))
        assertNull(forecast(week(50.0, now.minus(Duration.ofMinutes(1))), now))
        val info = UsageWindow("claude", "claude:resets", "Reset dei limiti disponibili", 0.0, null, null, note = "2")
        assertNull(forecast(info, now))
    }

    @Test fun exhausted() {
        val w = week(100.0, now.plus(Duration.ofDays(2)))
        val f = forecast(w, now)!!
        assertTrue(f.exhausted)
        assertEquals(now, f.runsOutAt)
        assertEquals("Esaurita: torna disponibile al reset di dom 12:00", forecastText(w, now, utc))
        assertEquals("Esaurita", forecastShort(w, now, utc))
        assertNull(forecastAlert(w, now, utc))
    }

    // ---------- avviso «finisci prima del reset» ----------

    @Test fun forecastAlertOncePerWindow() {
        val s = AlertSettings(thresholdsLong = emptyList(), paceEnabled = false)
        val w = week(30.0, now.plus(Duration.ofDays(5)))
        val (alerts, state) = evaluate(listOf(w), s, emptyMap(), now, utc)
        val a = forecastAlerts(alerts).single()
        assertEquals("claude:seven_day:forecast", a.key)
        assertEquals("Claude · Settimana: finisci prima del reset", a.title)
        assertEquals("Al ritmo attuale finisci mer verso le 04:00, prima del reset di mer 12:00. Ora sei al 30%.", a.text)
        assertTrue(state.getValue("claude:seven_day").forecastNotified)
        // stesso stato: nessun nuovo avviso
        val (again, state2) = evaluate(listOf(w), s, state, now, utc)
        assertTrue(forecastAlerts(again).isEmpty())
        // finestra nuova: l'avviso torna
        val fresh = week(30.0, now.plus(Duration.ofDays(5)).plus(Duration.ofHours(1)))
        assertEquals(listOf("claude:seven_day:forecast"), forecastAlerts(evaluate(listOf(fresh), s, state2, now, utc).first).map { it.key })
        // lo stato salvato e riletto conserva l'avviso già dato
        assertEquals(state, stateFromJson(stateToJson(state)))
        assertTrue(stateFromJson(stateToJson(state)).getValue("claude:seven_day").forecastNotified)
    }

    @Test fun forecastAlertWhenNotNeeded() {
        val s = AlertSettings(thresholdsLong = emptyList(), paceEnabled = false)
        fun fc(ws: List<UsageWindow>, settings: AlertSettings = s): List<Alert> =
            forecastAlerts(evaluate(ws, settings, emptyMap(), now, utc).first)

        assertTrue(fc(listOf(week(10.0, now.plus(Duration.ofDays(4))))).isEmpty())          // arrivi al reset
        val low = week(15.0, now.plus(Duration.ofDays(6)))                                   // finisce prima, ma al 15%
        assertNotNull(forecast(low, now)!!.runsOutAt)
        assertTrue(fc(listOf(low)).isEmpty())
        assertTrue(fc(listOf(week(30.0, now.plus(Duration.ofDays(5)))), s.copy(forecastEnabled = false)).isEmpty())
        val short = session(30.0, now.plus(Duration.ofHours(4)))                             // sessione che finisce prima
        assertNotNull(forecast(short, now)!!.runsOutAt)
        assertTrue(fc(listOf(short)).isEmpty())
    }

    // ---------- finestra più critica (mod. 6) ----------

    @Test fun criticalOrder() {
        val weekRunsOut = week(60.0, now.plus(Duration.ofDays(4)))
        val sessionCalm = session(70.0, now.plus(Duration.ofMinutes(30)))
        assertEquals(listOf(weekRunsOut, sessionCalm), criticalFirst(listOf(sessionCalm, weekRunsOut), now))
        assertEquals("finisce prima del reset", criticalReason(weekRunsOut, now))
        assertNull(criticalReason(sessionCalm, now))

        val codexOut = week(100.0, now.plus(Duration.ofDays(3)), provider = "codex")
        assertEquals(codexOut, criticalFirst(listOf(sessionCalm, weekRunsOut, codexOut), now).first())
        assertEquals("esaurita", criticalReason(codexOut, now))

        val sooner = week(90.0, now.plus(Duration.ofDays(4)), provider = "codex")           // finisce ben prima
        assertEquals(listOf(sooner, weekRunsOut), criticalFirst(listOf(weekRunsOut, sooner), now))

        val a = week(50.0, null, provider = "codex")
        val b = week(50.0, null, provider = "claude")
        assertEquals(listOf(b, a), criticalFirst(listOf(a, b), now))
        assertNull(mostCritical(emptyList(), now))
    }

    @Test fun criticalSkipsInfoRows() {
        val info = UsageWindow("claude", "claude:resets", "Reset dei limiti disponibili", 0.0, null, null, note = "2")
        val w = week(10.0, null)
        assertEquals(listOf(w), criticalFirst(listOf(info, w), now))
        assertEquals(w, mostCriticalOf("claude", listOf(info, w), now))
    }

    @Test fun widgetHeadlineOnePerProviderByCriticality() {
        val claudeWeek = week(60.0, now.plus(Duration.ofDays(4)))                            // finisce prima del reset
        val claudeSession = session(70.0, now.plus(Duration.ofMinutes(30)))                  // tranquilla
        val codexWeek = week(80.0, now.plus(Duration.ofHours(12)), provider = "codex")       // arriva al reset
        val info = UsageWindow("codex", "codex:resets", "Reset", 0.0, null, null, note = "3")
        val shown = UsageWidget.headline(listOf(claudeSession, claudeWeek, codexWeek, info), now)
        assertEquals(listOf(claudeWeek, codexWeek), shown)
    }

    // ---------- previsione di Claude (mod. 56) ----------

    private val now56: Instant = Instant.parse("2026-09-09T12:00:00Z")   // mercoledì

    @Test fun claudePacePercent() {
        val ws = Parsers.claude("""{"seven_day":{"utilization":40.0,"resets_at":"2026-09-14T00:00:00Z",
            "pace":{"projected_utilization":92}}}""", now56)
        assertEquals(listOf("claude:seven_day"), ws.map { it.key })                          // nessuna riga «:pace»
        val w = ws[0]
        assertEquals(92.0, w.vendorAtReset!!, 0.0)
        assertEquals(ForecastSource.SERVICE, forecast(w, now56)!!.source)
        assertEquals("Previsione di Claude: al ritmo attuale arrivi al reset di lun 00:00 con circa il 92%: nessun problema",
            forecastText(w, now56, utc))
    }

    @Test fun claudePaceTime() {
        val w = Parsers.claude("""{"five_hour":{"utilization":30.0,"resets_at":"2026-09-09T17:00:00Z",
            "pace":{"runs_out_at":"2026-09-09T15:00:00Z"}}}""", now56)[0]
        assertEquals("Previsione di Claude: al ritmo attuale finisci mer verso le 15:00, prima del reset di mer 17:00",
            forecastText(w, now56, utc))
        // senza «pace» torna il calcolo dell'app: alle 12:00 la sessione è appena iniziata (nessuna previsione),
        // un'ora dopo la previsione è la propria
        val own = Parsers.claude("""{"five_hour":{"utilization":30.0,"resets_at":"2026-09-09T17:00:00Z"}}""", now56)[0]
        assertNull(own.vendorAtReset); assertNull(own.vendorRunsOutAt); assertNull(own.vendorText)
        assertNull(forecast(own, now56))
        assertEquals(ForecastSource.OWN, forecast(own, now56.plus(Duration.ofHours(1)))!!.source)
    }

    @Test fun claudePaceTextAndOddShapes() {
        val w = Parsers.claude("""{"seven_day":{"utilization":40.0,"resets_at":"2026-09-14T00:00:00Z",
            "pace":{"message":"Al ritmo attuale ci arrivi"}}}""", now56)[0]
        assertEquals("Previsione di Claude: Al ritmo attuale ci arrivi", forecastText(w, now56, utc))
        for (odd in listOf("""{"strange":[1,2]}""", "\"on_track\"", "7", "null", """{"projected_utilization":true}""")) {
            val o = Parsers.claude("""{"seven_day":{"utilization":40.0,"pace":$odd}}""", now56)[0]
            assertNull(odd, o.vendorAtReset); assertNull(odd, o.vendorRunsOutAt); assertNull(odd, o.vendorText)
        }
    }

    @Test fun serviceForecastRunsOutFromPercent() {
        // il servizio dice 120% al reset: finisce prima, con l'ora ricavata dalla sua percentuale
        val w = week(40.0, now.plus(Duration.ofDays(4))).copy(vendorAtReset = 120.0)
        val f = forecast(w, now)!!
        assertEquals(ForecastSource.SERVICE, f.source)
        assertEquals(120.0, f.atReset!!, 0.0)
        assertEquals(now.plus(Duration.ofDays(3)), f.runsOutAt)                              // 60 punti su 80 dei 4 giorni restanti
        // ora di esaurimento dopo il reset: nessuna percentuale
        val later = week(40.0, now.plus(Duration.ofDays(4))).copy(vendorRunsOutAt = now.plus(Duration.ofDays(5)))
        assertEquals("Previsione di Claude: al ritmo attuale arrivi al reset di mar 12:00: nessun problema", forecastText(later, now, utc))
        assertEquals("Arrivi al reset", forecastShort(later, now, utc))
    }

    @Test fun vendorFieldsSurviveSerialization() {
        val ws = listOf(
            week(40.0, now.plus(Duration.ofDays(4))).copy(vendorAtReset = 92.0),
            session(30.0, now.plus(Duration.ofHours(4))).copy(vendorRunsOutAt = Instant.parse("2026-11-27T15:00:00Z")),
            week(10.0, now.plus(Duration.ofDays(4)), provider = "codex").copy(vendorText = "Al ritmo attuale ci arrivi"),
        )
        assertEquals(ws, windowsFromJson(windowsToJson(ws)))
    }
}
