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
        assertEquals("Esaurita fino a dom 12:00", forecastShort(w, now, utc))
        assertNull(forecastAlert(w, now, utc))
    }

    // ---------- avviso «finisci prima del reset» ----------

    @Test fun forecastAlertOncePerWindow() {
        val s = AlertSettings(thresholdsLong = emptyList(), paceEnabled = false)
        val w = week(40.0, now.plus(Duration.ofDays(5)))                                     // 140% al reset
        val (alerts, state) = evaluate(listOf(w), s, emptyMap(), now, utc)
        val a = forecastAlerts(alerts).single()
        assertEquals("claude:seven_day:forecast", a.key)
        assertEquals("Claude · Settimana: finisci prima del reset", a.title)
        assertEquals("Al ritmo attuale finisci lun verso le 12:00, prima del reset di mer 12:00. Ora sei al 40%.", a.text)
        assertTrue(state.getValue("claude:seven_day").forecastNotified)
        // stesso stato: nessun nuovo avviso
        val (again, state2) = evaluate(listOf(w), s, state, now, utc)
        assertTrue(forecastAlerts(again).isEmpty())
        // finestra nuova: l'avviso torna
        val fresh = week(40.0, now.plus(Duration.ofDays(5)).plus(Duration.ofHours(1)))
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
        val near = week(30.0, now.plus(Duration.ofDays(5)))                                  // 105%: entro il margine
        assertNotNull(forecast(near, now)!!.runsOutAt)
        assertTrue(fc(listOf(near)).isEmpty())
        assertTrue(fc(listOf(week(40.0, now.plus(Duration.ofDays(5)))), s.copy(forecastEnabled = false)).isEmpty())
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
        assertEquals("Previsione di Claude: al ritmo attuale arrivi al reset di lun 00:00 con circa il 92%: al limite",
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

    // ---------- stato vecchio, ritmo e previsione insieme ----------

    @Test fun oldStateWithoutForecastKeyStartsFromPace() {
        val reset = now.plus(Duration.ofDays(5)).toString()
        val loaded = stateFromJson("""{
            "claude:seven_day":{"resets_at":"$reset","notified":[],"pace_notified":true},
            "codex:seven_day":{"resets_at":"$reset","notified":[],"pace_notified":false},
            "cursor:seven_day":{"resets_at":"$reset","notified":[],"pace_notified":true,"forecast_notified":false}}""")
        assertTrue(loaded.getValue("claude:seven_day").forecastNotified)
        assertFalse(loaded.getValue("codex:seven_day").forecastNotified)
        assertFalse(loaded.getValue("cursor:seven_day").forecastNotified)                   // la chiave presente vince
        // subito dopo l'aggiornamento: chi aveva già avuto l'avviso sul ritmo non riceve anche la previsione
        val s = AlertSettings(thresholdsLong = emptyList(), dailyEnabled = false)
        val alerts = evaluate(listOf(week(40.0, now.plus(Duration.ofDays(5))),
            week(40.0, now.plus(Duration.ofDays(5)), provider = "codex")), s, loaded, now, utc).first
        assertEquals(listOf("codex:seven_day:forecast"), alerts.map { it.key })
    }

    @Test fun paceAndForecastTogetherGiveOneAlert() {
        val s = AlertSettings(thresholdsLong = emptyList(), dailyEnabled = false)              // ritmo e previsione accesi
        val w = week(40.0, now.plus(Duration.ofDays(5)))     // avanti di 11 punti sul ritmo (28,6%) e 140% al reset
        val (alerts, state) = evaluate(listOf(w), s, emptyMap(), now, utc)
        assertEquals(listOf("claude:seven_day:forecast"), alerts.map { it.key })
        assertTrue(state.getValue(w.key).paceNotified)
        assertTrue(state.getValue(w.key).forecastNotified)
        assertTrue(evaluate(listOf(w), s, state, now, utc).first.isEmpty())
        // previsione già data in questa finestra: se il ritmo si riarma e riscatta, arriva solo lui
        val rearmed = mapOf(w.key to state.getValue(w.key).copy(paceNotified = false))
        assertEquals(listOf("claude:seven_day:pace"), evaluate(listOf(w), s, rearmed, now, utc).first.map { it.key })
        // con la previsione spenta torna l'avviso sul ritmo
        assertEquals(listOf("claude:seven_day:pace"),
            evaluate(listOf(w), s.copy(forecastEnabled = false), emptyMap(), now, utc).first.map { it.key })
    }

    @Test fun paceAndForecastOverSeveralChecks() {
        val s = AlertSettings(thresholdsLong = emptyList(), dailyEnabled = false)
        val reset = now.plus(Duration.ofDays(5))                                             // settimana iniziata 2 giorni fa
        var st: Map<String, WindowState> = emptyMap()
        fun check(util: Double, at: Instant): List<String> {
            val (a, s2) = evaluate(listOf(week(util, reset)), s, st, at, utc)
            st = s2
            return a.map { it.key }
        }
        assertEquals(listOf("claude:seven_day:forecast"), check(40.0, now))                // 140% al reset
        assertTrue(st.getValue("claude:seven_day").paceNotified)
        assertTrue(check(45.0, now.plus(Duration.ofHours(6))).isEmpty())                   // ancora avanti di 13 punti: niente ritmo
        assertTrue(check(55.0, now.plus(Duration.ofDays(2))).isEmpty())                     // rientro (ideale 57%)
        assertFalse(st.getValue("claude:seven_day").paceNotified)
        val before = st
        assertEquals(listOf("claude:seven_day:pace"), check(85.0, now.plus(Duration.ofDays(3))))   // secondo sforamento
        val text = evaluate(listOf(week(85.0, reset)), s, before, now.plus(Duration.ofDays(3)), utc).first.single().text
        assertTrue(text, text.startsWith("Hai usato l'85%, a ritmo costante saresti al 71%."))
    }

    @Test fun noForecastWhenPaceAlreadyWarnedInSameOverrun() {
        // il ritmo avvisa quando la previsione è calcolabile (Claude dice 105%, entro il margine): poi Claude sale
        // al 130%, ma è lo stesso sforamento e la previsione non si aggiunge
        val s = AlertSettings(thresholdsLong = emptyList(), dailyEnabled = false)
        val reset = now.plus(Duration.ofDays(5))                                             // settimana iniziata 2 giorni fa
        var st: Map<String, WindowState> = emptyMap()
        fun check(w: UsageWindow, at: Instant): List<String> {
            val (a, s2) = evaluate(listOf(w), s, st, at, utc)
            st = s2
            return a.map { it.key }
        }
        assertEquals(listOf("claude:seven_day:pace"), check(week(40.0, reset).copy(vendorAtReset = 105.0), now))
        assertFalse(st.getValue("claude:seven_day").paceEarly)
        assertTrue(check(week(42.0, reset).copy(vendorAtReset = 130.0), now.plus(Duration.ofHours(6))).isEmpty())
        assertFalse(st.getValue("claude:seven_day").forecastNotified)
        assertTrue(check(week(55.0, reset), now.plus(Duration.ofDays(2))).isEmpty())         // rientro (ideale 57%)
        assertEquals(listOf("claude:seven_day:forecast"), check(week(85.0, reset), now.plus(Duration.ofDays(3))))
    }

    @Test fun earlyPaceDoesNotBlockForecast() {
        // partenza forte: 25% in 12 ore (previsione non ancora calcolabile) → ritmo; poi ancora più veloce → previsione
        // (con lo storico della mod. 54 conta il ritmo delle ultime 12 ore: +20 punti, quindi 285% al reset)
        val s = AlertSettings(thresholdsLong = emptyList(), dailyEnabled = false)
        val reset = now.plus(Duration.ofDays(6)).plus(Duration.ofHours(12))
        val (a1, st1) = evaluate(listOf(week(25.0, reset)), s, emptyMap(), now, utc)
        assertEquals(listOf("claude:seven_day:pace"), a1.map { it.key })
        assertTrue(st1.getValue("claude:seven_day").paceEarly)
        assertTrue(stateFromJson(stateToJson(st1)).getValue("claude:seven_day").paceEarly)   // salvato e riletto
        val (a2, st2) = evaluate(listOf(week(45.0, reset)), s, st1, now.plus(Duration.ofHours(12)), utc)
        assertEquals(listOf("claude:seven_day:forecast"), a2.map { it.key })
        assertTrue(st2.getValue("claude:seven_day").paceNotified)
        assertFalse(st2.getValue("claude:seven_day").paceEarly)
    }

    @Test fun forecastMarksPaceSoPaceDoesNotFollow() {
        // metà settimana al 57,5%: 115% al reset (oltre 110), avanti solo 7,5 punti → solo previsione
        val s = AlertSettings(thresholdsLong = emptyList(), dailyEnabled = false)
        val reset = now.plus(Duration.ofHours(84))
        val (a1, st1) = evaluate(listOf(week(57.5, reset)), s, emptyMap(), now, utc)
        assertEquals(listOf("claude:seven_day:forecast"), a1.map { it.key })
        // 12 ore dopo al 70%: avanti di 12,9 punti; senza la marcatura del ritmo partirebbe «troppo veloce»
        val later = now.plus(Duration.ofHours(12))
        assertTrue(evaluate(listOf(week(70.0, reset)), s, st1, later, utc).first.isEmpty())
        val unmarked = mapOf("claude:seven_day" to st1.getValue("claude:seven_day").copy(paceNotified = false))
        assertEquals(listOf("claude:seven_day:pace"), evaluate(listOf(week(70.0, reset)), s, unmarked, later, utc).first.map { it.key })
    }

    @Test fun forecastWithPaceOffIgnoresPaceFlag() {
        val s = AlertSettings(thresholdsLong = emptyList(), dailyEnabled = false, paceEnabled = false)
        val reset = now.plus(Duration.ofHours(84))
        val state = mapOf("claude:seven_day" to WindowState(resetsAt = reset.toString(), paceNotified = true, forecastNotified = false))
        assertEquals(listOf("claude:seven_day:forecast"), evaluate(listOf(week(57.5, reset)), s, state, now, utc).first.map { it.key })
    }

    @Test fun fmtPctTenthsHalfUpLikeWindows() {
        assertEquals(listOf("0,2", "0,3", "14,3", "2,0", "0,1", "-0,2", "10,0"),
            listOf(0.15, 0.25, 14.285714, 2.0, 0.05, -0.25, 9.95).map { fmtPct(it) })
        assertEquals("0,0", fmtPct(Double.NaN))
    }

    @Test fun nonFiniteNumbersAreDropped() {
        val ws = Parsers.claude("""{"five_hour":{"utilization":"NaN","resets_at":"2026-09-09T17:00:00Z"},
            "seven_day":{"utilization":40.0,"pace":{"projected_utilization":"Infinity"}}}""", now56)
        assertEquals(listOf("claude:seven_day"), ws.map { it.key })
        assertNull(ws[0].vendorAtReset)
        val or = Parsers.openRouterKey("""{"data":{"limit":"Infinity","limit_remaining":1}}""", now)
        assertTrue(or.isEmpty())
    }

    @Test fun currencyLabelsRoundHalfUp() {
        assertEquals("Limite della chiave (13 $)",
            Parsers.openRouterKey("""{"data":{"limit":12.5,"limit_remaining":10.0}}""", now)[0].label)
    }

    @Test fun otherAlertsUseArticles() {
        val s = AlertSettings(thresholdsLong = emptyList(), forecastEnabled = false, dailyEnabled = false, paceMargin = 5)
        val t1 = evaluate(listOf(week(80.0, now.plus(Duration.ofDays(2)))), s, emptyMap(), now, utc).first[0].text
        assertTrue(t1, t1.startsWith("Hai usato l'80%, a ritmo costante saresti al 71%."))
        val early = now.plus(Duration.ofDays(7)).minus(Duration.ofSeconds(13 * 3600 + 26 * 60 + 24))   // ideale esattamente 8%
        val t2 = evaluate(listOf(week(20.0, early)), s, emptyMap(), now, utc).first[0].text
        assertTrue(t2, t2.startsWith("Hai usato il 20%, a ritmo costante saresti all'8%."))
        val ds = AlertSettings(thresholdsLong = emptyList(), paceEnabled = false, forecastEnabled = false)
        val ws = mapOf("claude:seven_day" to WindowState(resetsAt = now.plus(Duration.ofDays(2)).toString(),
            day = "2026-11-27", dayStart = 60.0, lastUtil = 60.0))
        val t3 = evaluate(listOf(week(80.0, now.plus(Duration.ofDays(2)))), ds, ws, now, utc).first[0].text
        assertTrue(t3, t3.endsWith("Ora sei all'80%."))
    }

    // ---------- sottotitolo del widget ----------

    @Test fun widgetSubtitleRule() {
        val today = WindowState(dayStart = 5.0)
        // esaurita o che finisce prima del reset: sempre la previsione, anche se c'è «oggi»
        assertEquals("Esaurita fino a dom 12:00", widgetSubtitle(week(100.0, now.plus(Duration.ofDays(2))), today, now, utc))
        assertEquals("Finisci lun 12:00, prima del reset", widgetSubtitle(week(40.0, now.plus(Duration.ofDays(5))), today, now, utc))
        assertEquals("Esaurita", widgetSubtitle(week(100.0, null), today, now, utc))
        // lunghe tranquille: oggi, poi previsione, poi reset
        assertEquals("Oggi +5,0% su 14,3% al giorno (restano 9,3 punti)",
            widgetSubtitle(week(10.0, now.plus(Duration.ofDays(4))), today, now, utc))
        assertEquals("Arrivi al reset con circa il 23%", widgetSubtitle(week(10.0, now.plus(Duration.ofDays(4))), null, now, utc))
        assertEquals("reset ven 04/12 00:00 (tra 6 g 12 h)",
            widgetSubtitle(week(5.0, now.plus(Duration.ofDays(6)).plus(Duration.ofHours(12))), null, now, utc))
        // sessioni: previsione solo se finisce prima o è esaurita, altrimenti il reset
        assertEquals("reset ven 13:00 (tra 1 h 0 min)", widgetSubtitle(session(10.0, now.plus(Duration.ofHours(1))), null, now, utc))
        assertEquals("Finisci ven 12:30, prima del reset", widgetSubtitle(session(80.0, now.plus(Duration.ofHours(3))), null, now, utc))
        assertEquals("Esaurita fino a ven 13:00", widgetSubtitle(session(100.0, now.plus(Duration.ofHours(1))), null, now, utc))
    }

    // ---------- bordi ----------

    @Test fun edgeFirst10PercentAnd15Minutes() {
        val tenth: Duration = week7.dividedBy(10)                                            // 16,8 ore
        assertNotNull(forecast(week(30.0, now.plus(week7).minus(tenth)), now))
        assertNull(forecast(week(30.0, now.plus(week7).minus(tenth).plusSeconds(1)), now))
        assertNotNull(forecast(session(30.0, now.plus(Duration.ofMinutes(285))), now))
        assertNull(forecast(session(30.0, now.plus(Duration.ofMinutes(285)).plusSeconds(1)), now))
    }

    @Test fun edgeExactly100And100PlusMargin() {
        val half: Instant = now.plus(Duration.ofHours(84))                                   // metà settimana
        val at100 = week(50.0, half)
        val f = forecast(at100, now)!!
        assertEquals(100.0, f.atReset!!, 0.0)
        assertNull(f.runsOutAt)
        assertEquals("Al ritmo attuale arrivi al reset di mar 00:00 con circa il 100%: al limite", forecastText(at100, now, utc))
        assertNull(forecastAlert(at100, now, utc))
        assertNull(criticalReason(at100, now))
        val at110 = week(55.0, half)                                                         // esattamente 100 + margine 10
        assertEquals(110.0, forecast(at110, now)!!.atReset!!, 0.0)
        assertNotNull(forecast(at110, now)!!.runsOutAt)
        assertNull(forecastAlert(at110, now, utc, 10))
        assertEquals("finisce prima del reset", criticalReason(at110, now))                  // l'ordine non usa il margine
        assertNotNull(forecastAlert(week(56.0, half), now, utc, 10))                         // 112%
        // il margine viene dalle impostazioni del ritmo
        val s = AlertSettings(thresholdsLong = emptyList(), paceEnabled = false)
        assertTrue(evaluate(listOf(at110), s, emptyMap(), now, utc).first.isEmpty())
        assertEquals(listOf("claude:seven_day:forecast"),
            evaluate(listOf(at110), s.copy(paceMargin = 5), emptyMap(), now, utc).first.map { it.key })
    }

    // ---------- testi: articoli, arrotondamento, date ----------

    @Test fun articles() {
        assertEquals(listOf("lo 0%", "l'1%", "l'8%", "l'11%", "il 18%", "il 23%", "l'80%", "l'89%", "il 100%", "il 108%",
            "l'800%", "il 1000%", "l'8000%"),
            listOf(0, 1, 8, 11, 18, 23, 80, 89, 100, 108, 800, 1000, 8000).map { pctArticolo(it) })
        assertEquals(listOf("allo 0%", "all'8%", "all'11%", "al 23%", "all'80%"), listOf(0, 8, 11, 23, 80).map { pctAl(it) })
        val w = week(40.0, now.plus(Duration.ofDays(4))).copy(vendorAtReset = 80.0)
        assertEquals("Arrivi al reset con circa l'80%", forecastShort(w, now, utc))
        assertTrue(forecastText(w, now, utc)!!.endsWith("con circa l'80%: nessun problema"))
    }

    @Test fun roundingHalfUpLikeWindows() {
        assertEquals(listOf(79, 1, 3, 23, 78), listOf(78.5, 0.5, 2.5, 22.5, 78.49).map { roundPct(it) })
        val own = week(39.25, now.plus(Duration.ofHours(84)))                                // 78,5% al reset
        assertEquals(78.5, forecast(own, now)!!.atReset!!, 0.0)
        assertTrue(forecastText(own, now, utc)!!.endsWith("con circa il 79%: nessun problema"))
        assertEquals("Arrivi al reset con circa il 79%", forecastShort(own, now, utc))
        val a = forecastAlert(week(22.5, now.plus(Duration.ofDays(6))), now, utc)!!          // 157,5% al reset
        assertEquals("Al ritmo attuale finisci lun verso le 22:40, prima del reset di gio 03/12 12:00. Ora sei al 23%.", a.text)
    }

    @Test fun tightAbove90() {
        val w = week(40.0, now.plus(Duration.ofDays(4)))
        assertTrue(forecastText(w.copy(vendorAtReset = 90.0), now, utc)!!.endsWith("circa il 90%: nessun problema"))
        assertTrue(forecastText(w.copy(vendorAtReset = 90.5), now, utc)!!.endsWith("circa il 91%: al limite"))
        // solo l'ora del servizio, poco dopo il reset: 60 punti in 97 ore, al reset (96 ore) sei al 99%
        val justAfter = w.copy(vendorRunsOutAt = now.plus(Duration.ofDays(4)).plus(Duration.ofHours(1)))
        assertEquals("Previsione di Claude: al ritmo attuale arrivi al reset di mar 12:00: al limite", forecastText(justAfter, now, utc))
    }

    @Test fun dateFromSixDays() {
        assertEquals("Esaurita: torna disponibile al reset di gio 03/12 12:00",
            forecastText(week(100.0, now.plus(Duration.ofDays(6))), now, utc))
        assertEquals("Esaurita: torna disponibile al reset di gio 11:59",
            forecastText(week(100.0, now.plus(Duration.ofDays(6)).minus(Duration.ofMinutes(1))), now, utc))
        val month = UsageWindow("cursor", "cursor:plan", "Mese", 40.0, now.plus(Duration.ofDays(20)), Duration.ofDays(30))
        assertEquals("Al ritmo attuale finisci sab 12/12 verso le 12:00, prima del reset di gio 17/12 12:00",
            forecastText(month, now, utc))
        assertEquals("Finisci sab 12/12 12:00, prima del reset", forecastShort(month, now, utc))
    }

    @Test fun dstOctober2026Rome() {
        val rome: ZoneId = ZoneId.of("Europe/Rome")
        val n: Instant = Instant.parse("2026-10-24T10:00:00Z")                               // sab 12:00 (ora legale)
        val reset: Instant = Instant.parse("2026-10-28T10:00:00Z")                           // mer 11:00 (ora solare)
        assertEquals("Al ritmo attuale arrivi al reset di mer 11:00 con circa il 70%: nessun problema",
            forecastText(week(30.0, reset), n, rome))
        val w = week(60.0, reset)
        assertEquals(Instant.parse("2026-10-26T10:00:00Z"), forecast(w, n)!!.runsOutAt)       // 48 ore vere dopo
        assertEquals("Al ritmo attuale finisci lun verso le 11:00, prima del reset di mer 11:00", forecastText(w, n, rome))
        assertEquals("Finisci lun 11:00, prima del reset", forecastShort(w, n, rome))
    }

    @Test fun dstMarch2027Rome() {
        val rome: ZoneId = ZoneId.of("Europe/Rome")
        val n: Instant = Instant.parse("2027-03-26T11:00:00Z")                               // ven 12:00 (ora solare)
        val w = week(60.0, Instant.parse("2027-03-30T11:00:00Z"))                            // mar 13:00 (ora legale)
        assertEquals("Al ritmo attuale finisci dom verso le 13:00, prima del reset di mar 13:00", forecastText(w, n, rome))
        assertEquals("Al ritmo attuale finisci dom verso le 13:00, prima del reset di mar 13:00. Ora sei al 60%.",
            forecastAlert(w, n, rome)!!.text)
    }

    // ---------- previsione del servizio: frase, ora passata, ora sola ----------

    @Test fun alertWithClaudeSentenceUsesOwnText() {
        // Claude dà solo una frase: la riga dell'app la mostra, ma l'avviso nasce dal calcolo proprio e usa la sua frase
        val w = week(40.0, now.plus(Duration.ofDays(5))).copy(vendorText = "Al ritmo attuale finisci presto.")
        assertEquals("Previsione di Claude: Al ritmo attuale finisci presto.", forecastText(w, now, utc))
        val a = forecastAlert(w, now, utc)!!
        assertEquals("Al ritmo attuale finisci lun verso le 12:00, prima del reset di mer 12:00. Ora sei al 40%.", a.text)
        assertFalse(a.text.contains(".."))
    }

    @Test fun serviceTimeAlreadyPassedUsesOwnForecast() {
        val w = week(40.0, now.plus(Duration.ofDays(4))).copy(vendorRunsOutAt = now.minus(Duration.ofHours(1)))
        val f = forecast(w, now)!!
        assertEquals(ForecastSource.OWN, f.source)
        assertNull(f.runsOutAt)
        assertEquals(93, roundPct(f.atReset!!))
        assertEquals("Al ritmo attuale arrivi al reset di mar 12:00 con circa il 93%: al limite", forecastText(w, now, utc))
        // ora del servizio non ancora passata: vale la sua
        val later = week(40.0, now.plus(Duration.ofDays(4))).copy(vendorRunsOutAt = now.plus(Duration.ofDays(1)))
        assertEquals(ForecastSource.SERVICE, forecast(later, now)!!.source)
        assertEquals(now.plus(Duration.ofDays(1)), forecast(later, now)!!.runsOutAt)
    }

    @Test fun serviceTimeAlertUsesEquivalentPercent() {
        // solo l'ora di esaurimento: 60 punti in 1 giorno su 4 restanti = 280% al reset, ben oltre il margine
        val soon = week(40.0, now.plus(Duration.ofDays(4))).copy(vendorRunsOutAt = now.plus(Duration.ofDays(1)))
        assertEquals("Previsione di Claude: al ritmo attuale finisci sab verso le 12:00, prima del reset di mar 12:00. " +
            "Ora sei al 40%.", forecastAlert(soon, now, utc)!!.text)
        // finisce poco prima del reset: 60 punti in 3,9 giorni su 4 = 101,5%, sotto 100 + 10
        val late = week(40.0, now.plus(Duration.ofDays(4)))
            .copy(vendorRunsOutAt = now.plus(Duration.ofDays(3)).plus(Duration.ofHours(21)).plus(Duration.ofMinutes(36)))
        assertNotNull(forecast(late, now)!!.runsOutAt)
        assertNull(forecastAlert(late, now, utc))
    }

    // ---------- ritocchi finali: crediti di Copilot, reset imminente ----------

    @Test fun copilotCreditsTenthsHalfUpLikeWindows() {
        val ws = Parsers.copilot("""{"token_based_billing":true,"quota_reset_date":"2026-12-01",
            "quota_snapshots":{"premium_interactions":{"credits_used":287.25,"entitlement":300}}}""")
        assertEquals(listOf("287,3 usati su 300 compresi"), ws.filter { it.key == "copilot:credits_used" }.map { it.note })
    }

    @Test fun formatResetUnderOneSecondIsInProgress() {
        assertEquals("reset in corso", formatReset(now.plusMillis(500), now, utc))
        assertTrue(formatReset(now.plusSeconds(1), now, utc) != "reset in corso")
    }
}
