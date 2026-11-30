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

/**
 * Mod. 2 (riserva e deficit, budget), 3 (giorni di uso) e 54 (ritmo recente).
 * Come windows/tests/test_ritmo.py.
 */
class RitmoTest {
    private val utc: ZoneId = ZoneOffset.UTC
    private val rome: ZoneId = ZoneId.of("Europe/Rome")
    private val week7: Duration = Duration.ofDays(7)
    private val h: Long = 3_600_000L

    // Settimana dal lun 16/11/2026 00:00 UTC al lun 23/11 00:00; a metà = gio 19/11 12:00.
    private val start: Instant = Instant.parse("2026-11-16T00:00:00Z")
    private val reset: Instant = Instant.parse("2026-11-23T00:00:00Z")
    private val half: Instant = start.plus(Duration.ofHours(84))

    private fun week(util: Double, reset: Instant = this.reset, workDays: Int = 7): UsageWindow =
        UsageWindow("claude", "claude:seven_day", "Settimana", util, reset, week7, workDays = workDays)

    private fun session(util: Double, reset: Instant): UsageWindow =
        UsageWindow("claude", "claude:five_hour", "Sessione 5 ore", util, reset, Duration.ofHours(5))

    // ---------- mod. 2: riserva, deficit e budget ----------

    @Test fun onPaceHalfWeek() {
        val w = week(50.0)
        assertEquals("in linea (ideale 50%)", paceText(w, half, utc))
        assertEquals("puoi usare il 14,3% al giorno fino al reset", budgetText(w, half, utc))
    }

    @Test fun deficitAndReserve() {
        val w = week(70.0)
        assertEquals("in deficit di 20% (ideale 50%)", paceText(w, half, utc))
        assertEquals("puoi usare l'8,6% al giorno fino al reset", budgetText(w, half, utc))
        assertEquals("in deficit di 20% (ideale 50%) · puoi usare l'8,6% al giorno fino al reset", paceLine(w, half, utc))
        assertEquals("in riserva di 20% (ideale 50%)", paceText(week(30.0), half, utc))
    }

    @Test fun budgetLessThanOneDay() {
        val now: Instant = reset.minus(Duration.ofHours(12))
        assertEquals("puoi usare il 40,0% fino al reset", budgetText(week(60.0), now, utc))
    }

    @Test fun noBudgetWhenExhaustedOrSession() {
        assertNull(budgetText(week(100.0), half, utc))
        assertNull(budgetText(week(50.0, reset = half), half, utc))
        assertNull(budgetText(session(20.0, half.plus(Duration.ofHours(2))), half, utc))
        assertEquals("in deficit di 50% (ideale 50%)", paceLine(week(100.0), half, utc))   // senza budget
    }

    @Test fun dailyQuotaAlertUnchanged() {
        val w = week(30.0)
        val today: String = half.atZone(utc).toLocalDate().toString()
        val state = mapOf(w.key to WindowState(resetsAt = reset.toString(), day = today, dayStart = 10.0, lastUtil = 10.0))
        val (alerts, _) = evaluate(listOf(w), AlertSettings(), state, half, utc)
        val day: Alert = alerts.single { it.key.endsWith(":day") }
        assertEquals("Oggi hai usato 20,0 punti, la quota giornaliera è 14,3% (100% / 7 giorni). Ora sei al 30%.", day.text)
    }

    @Test fun articlesWithOneDecimal() {
        assertEquals("l'8,6%", pctArticolo1(8.6))
        assertEquals("lo 0,5%", pctArticolo1(0.5))
        assertEquals("l'11,2%", pctArticolo1(11.2))
        assertEquals("il 14,3%", pctArticolo1(14.3))
        assertEquals("l'1,0%", pctArticolo1(1.04))
        assertEquals("l'80,0%", pctArticolo1(80.0))
        assertEquals("l'1,0%", pctArticolo1(0.96))
    }

    // ---------- mod. 3: giorni di uso ----------

    // Settimana da lun 16/11/2026 09:00 a lun 23/11 09:00 a Roma; giovedì sera alle 20:00, al 70%.
    private val romeReset: Instant = Instant.parse("2026-11-23T08:00:00Z")
    private val thuEvening: Instant = Instant.parse("2026-11-19T19:00:00Z")

    @Test fun workDaysPace() {
        assertEquals("in linea (ideale 69%)", paceText(week(70.0, romeReset, 5), thuEvening, rome))
        assertEquals("in deficit di 21% (ideale 49%)", paceText(week(70.0, romeReset, 7), thuEvening, rome))
        assertEquals("in linea (ideale 69%) · puoi usare il 19,5% al giorno di uso fino al reset",
            paceLine(week(70.0, romeReset, 5), thuEvening, rome))
    }

    @Test fun workDaysForecast() {
        val five = week(70.0, romeReset, 5)
        assertEquals("Al ritmo attuale finisci lun verso le 07:34, prima del reset di lun 09:00", forecastText(five, thuEvening, rome))
        assertEquals(70.0 * 120.0 / 83.0, forecast(five, thuEvening, rome)!!.atReset!!, 1e-9)   // 101%
        assertNull(forecastAlert(five, thuEvening, rome, 10))
        val seven = week(70.0, romeReset, 7)
        assertEquals("Al ritmo attuale finisci sab verso le 07:34, prima del reset di lun 09:00", forecastText(seven, thuEvening, rome))
        assertNotNull(forecastAlert(seven, thuEvening, rome, 10))
    }

    @Test fun workDaysDailyQuota() {
        val w = week(70.0, romeReset, 5)
        assertEquals(20.0, dailyQuota(w)!!, 1e-9)
        val today: String = thuEvening.atZone(rome).toLocalDate().toString()
        val state = mapOf(w.key to WindowState(resetsAt = romeReset.toString(), day = today, dayStart = 45.0, lastUtil = 45.0,
            forecastNotified = true, paceNotified = true))
        val (alerts, _) = evaluate(listOf(week(70.0, romeReset)), AlertSettings(workDays = 5), state, thuEvening, rome)
        val day: Alert = alerts.single { it.key.endsWith(":day") }
        assertEquals("Oggi hai usato 25,0 punti, la quota giornaliera è 20,0% (100% / 5 giorni di uso). Ora sei al 70%.", day.text)
    }

    @Test fun weekendDoesNotMoveExpected() {
        val w = week(30.0, romeReset, 5)
        val sat: Double = expectedUtilization(w, Instant.parse("2026-11-21T09:00:00Z"), rome)!!
        val sun: Double = expectedUtilization(w, Instant.parse("2026-11-22T21:00:00Z"), rome)!!
        assertEquals(sat, sun, 1e-12)
        assertEquals(sat, expectedUtilization(w, Instant.parse("2026-11-20T23:00:00Z"), rome)!!, 1e-12)   // ven 24:00
    }

    @Test fun workMillisDaylightSaving() {
        val r: Instant = Instant.parse("2026-10-26T08:00:00Z")   // lun 26/10 09:00, ora solare
        val s: Instant = r.minus(week7)                          // lun 19/10 10:00, ora legale
        assertEquals(119L * h, workMillis(s, r, 5, rome))
        assertEquals(95L * h, workMillis(s, r, 4, rome))
        assertEquals(168L * h, workMillis(s, r, 7, rome))
        assertEquals(0L, workMillis(r, s, 5, rome))
        assertTrue(isWorkDay(java.time.DayOfWeek.SATURDAY, 6))
        assertFalse(isWorkDay(java.time.DayOfWeek.SATURDAY, 5))
        // plusWorkMillis salta il fine settimana: ven 23:00 + 2 h di uso = lun 01:00
        assertEquals(Instant.parse("2026-10-26T00:00:00Z"), plusWorkMillis(Instant.parse("2026-10-23T21:00:00Z"), 2L * h, 5, rome))
    }

    @Test fun sevenDaysUnchanged() {
        val w = week(70.0)
        assertEquals(50.0, expectedUtilization(w, half, utc)!!, 1e-12)   // 84 h su 168
        assertEquals(25.0, expectedUtilization(w, start.plus(Duration.ofHours(42)), utc)!!, 1e-12)
        assertEquals(100.0 / 7, dailyQuota(w)!!, 1e-9)
    }

    @Test fun monthlyQuotaWithWorkDays() {
        // dicembre 2026 (dal 01/12 al 01/01): 23 giorni lun-ven → 100% / 23 = 4,35%
        val month = UsageWindow("cursor", "cursor:plan", "Mese", 50.0, Instant.parse("2027-01-01T00:00:00Z"),
            Duration.ofDays(31), workDays = 5)
        assertEquals(100.0 / 23, dailyQuota(month, utc)!!, 1e-9)
        val today = Instant.parse("2026-12-09T15:00:00Z")
        val state = mapOf(month.key to WindowState(resetsAt = month.resetsAt.toString(), day = "2026-12-09", dayStart = 40.0,
            lastUtil = 40.0, forecastNotified = true, paceNotified = true))
        val (alerts, _) = evaluate(listOf(month.copy(workDays = 7)), AlertSettings(workDays = 5), state, today, utc)
        val day: Alert = alerts.single { it.key.endsWith(":day") }
        assertEquals("Oggi hai usato 10,0 punti, la quota giornaliera è 4,3% (100% / 23 giorni di uso). Ora sei al 50%.", day.text)
    }

    // ---------- mod. 54: ritmo recente ----------

    /** Campioni ogni 15 min: 2% al giorno fino a 48 h, poi lineari fino a [at54] a 54 h. */
    private fun weekSamples(at54: Double): List<Sample> {
        var out: List<Sample> = emptyList()
        var m = 0L
        while (m <= 54L * 60L) {
            val hours: Double = m / 60.0
            val u: Double = if (hours <= 48.0) 2.0 * hours / 24.0 else 4.0 + (at54 - 4.0) * (hours - 48.0) / 6.0
            out = addSample(out, start.plus(Duration.ofMinutes(m)), u, true)
            m += 15
        }
        return out
    }

    private val at54h: Instant = start.plus(Duration.ofHours(54))

    @Test fun recentLongWindowTight() {
        val w = week(19.0)
        assertEquals("Al ritmo attuale arrivi al reset di lun 00:00 con circa il 59%: nessun problema", forecastText(w, at54h, utc))
        val ws = WindowState(resetsAt = reset.toString(), samples = weekSamples(19.0))
        val wf = enrichWindow(w, ws, 7, at54h, utc)
        assertEquals(16.5 / 24.0, wf.recentPerHour!!, 1e-9)
        assertEquals(24.0, wf.recentHours!!, 1e-9)   // dall'ultimo campione di 24 h fa
        assertEquals(ForecastBasis.RECENT, forecast(wf, at54h, utc)!!.basis)
        assertEquals("Al ritmo delle ultime 24 h arrivi al reset di lun 00:00 con circa il 97%: al limite", forecastText(wf, at54h, utc))
    }

    @Test fun recentLongWindowRunsOut() {
        val ws = WindowState(resetsAt = reset.toString(), samples = weekSamples(24.0))
        val wf = enrichWindow(week(24.0), ws, 7, at54h, utc)
        assertEquals("Al ritmo delle ultime 24 h finisci sab verso le 18:50, prima del reset di lun 00:00", forecastText(wf, at54h, utc))
        val a: Alert = forecastAlert(wf, at54h, utc, 10)!!
        assertFalse(a.critical)
        // senza lo storico la previsione media non avvisa
        assertNull(forecastAlert(week(24.0), at54h, utc, 10))
    }

    @Test fun recentSession() {
        val sStart: Instant = Instant.parse("2026-11-16T10:00:00Z")
        val sReset: Instant = sStart.plus(Duration.ofHours(5))
        val now: Instant = sStart.plus(Duration.ofMinutes(210))   // 13:30
        var samples: List<Sample> = emptyList()
        var m = 0L
        while (m <= 210L) {
            val u: Double = if (m <= 180L) 5.0 * m / 60.0 else 15.0 + 25.0 * (m - 180L) / 30.0
            samples = addSample(samples, sStart.plus(Duration.ofMinutes(m)), u, false)
            m += 5
        }
        val w = session(40.0, sReset)
        assertEquals("Al ritmo attuale arrivi al reset di lun 15:00 con circa il 57%: nessun problema", forecastText(w, now, utc))
        val wf = enrichWindow(w, WindowState(samples = samples), 7, now, utc)
        assertEquals(50.0, wf.recentPerHour!!, 1e-9)
        assertEquals(7, wf.workDays)
        assertEquals("Al ritmo degli ultimi 30 min finisci lun verso le 14:42, prima del reset di lun 15:00", forecastText(wf, now, utc))
    }

    @Test fun notEnoughDataFallsBackToAverage() {
        val t: Long = at54h.toEpochMilli()
        // meno di 20 h per un periodo lungo
        val few: List<Sample> = listOf(Sample(t - 19L * h, 10.0), Sample(t, 19.0))
        assertNull(recentPerHour(few, at54h, true))
        val wf = enrichWindow(week(19.0), WindowState(samples = few), 7, at54h, utc)
        assertNull(wf.recentPerHour)
        assertNull(wf.recentHours)
        assertEquals(ForecastBasis.AVERAGE, forecast(wf, at54h, utc)!!.basis)
        assertEquals(0.5, recentPerHour(listOf(Sample(t - 20L * h, 10.0), Sample(t, 20.0)), at54h, true)!!, 1e-9)
        // meno di 20 min per una sessione
        assertNull(recentPerHour(listOf(Sample(t - 15L * 60_000L, 10.0), Sample(t, 20.0)), at54h, false))
        assertEquals(45.0, recentPerHour(listOf(Sample(t - 20L * 60_000L, 5.0), Sample(t, 20.0)), at54h, false)!!, 1e-9)
        // nessun campione, oppure uno solo
        assertNull(recentPerHour(emptyList(), at54h, true))
        assertNull(recentPerHour(listOf(Sample(t, 20.0)), at54h, true))
        // un calo non dà un ritmo negativo
        assertEquals(0.0, recentPerHour(listOf(Sample(t - 21L * h, 30.0), Sample(t, 20.0)), at54h, true)!!, 1e-12)
    }

    @Test fun recentRespectsWorkDays() {
        val now: Instant = Instant.parse("2026-11-23T11:00:00Z")   // lun 23/11 12:00 a Roma, +24 punti
        // da ven 12:00: il ritmo copre tutto il buco (72 h), con 7 giorni 24 / 72
        val s: List<Sample> = listOf(Sample(Instant.parse("2026-11-20T11:00:00Z").toEpochMilli(), 10.0), Sample(now.toEpochMilli(), 34.0))
        assertEquals(1.0 / 3.0, recentPerHour(s, now, true, 7, rome)!!, 1e-9)
        // con lun-ven: tempo di uso ven 12-24 e lun 0-12 = 24 h; aumento nei giorni di uso 24 × 24/72 = 8 punti
        assertEquals(8.0 / 24.0, recentPerHour(s, now, true, 5, rome)!!, 1e-9)
        // da dom 12:00: solo 12 h di uso (lun 0-12), meno di 20 → niente ritmo recente
        val s2: List<Sample> = listOf(Sample(Instant.parse("2026-11-22T11:00:00Z").toEpochMilli(), 10.0), Sample(now.toEpochMilli(), 34.0))
        assertNull(recentPerHour(s2, now, true, 5, rome))
        // lun 03:00: 3 h di uso dopo il fine settimana → niente ritmo recente
        val early: Instant = Instant.parse("2026-11-23T02:00:00Z")
        assertNull(recentPerHour(listOf(Sample(early.toEpochMilli() - 30L * h, 10.0), Sample(early.toEpochMilli(), 12.0)), early, true, 5, rome))
    }

    @Test fun addSampleRules() {
        val t0: Instant = start
        val z: Long = t0.toEpochMilli()
        // il primo campione resta; quelli entro 10 min dal penultimo sono provvisori e vengono sostituiti
        var s: List<Sample> = addSample(emptyList(), t0, 1.0, true)
        s = addSample(s, t0.plusSeconds(240), 2.0, true)
        assertEquals(listOf(0L, 240_000L), s.map { it.t - z })
        s = addSample(s, t0.plusSeconds(480), 3.0, true)
        assertEquals(listOf(Sample(z, 1.0), Sample(z + 480_000L, 3.0)), s)
        s = addSample(s, t0.plusSeconds(600), 4.0, true)
        s = addSample(s, t0.plusSeconds(900), 5.0, true)
        assertEquals(listOf(0L, 600_000L, 900_000L), s.map { it.t - z })
        // con un controllo ogni 5 minuti i campioni restano ad almeno 10 minuti (tranne l'ultimo)
        var dense: List<Sample> = emptyList()
        for (i in 0..120 step 5) dense = addSample(dense, t0.plusSeconds(60L * i), i.toDouble(), true)
        assertTrue(dense.zipWithNext().dropLast(1).all { (a, b) -> b.t - a.t >= 600_000L })
        assertEquals(Sample(z + 7_200_000L, 120.0), dense.last())
        assertEquals(13, dense.size)
        // più vecchi di 26 h (o di 1 h per le sessioni) via, tranne l'ultimo prima del limite
        val old: List<Sample> = listOf(Sample(z, 1.0), Sample(z + h, 1.5), Sample(z + 3L * h, 2.0))
        assertEquals(old, addSample(old, t0.plus(Duration.ofHours(26)), 3.0, true).take(3))
        assertEquals(old, addSample(old, t0.plus(Duration.ofHours(26)).plusSeconds(1), 3.0, true).dropLast(1))
        assertEquals(listOf(Sample(z + h, 1.5), Sample(z + 3L * h, 2.0)),
            addSample(old, t0.plus(Duration.ofHours(27)).plusSeconds(1), 3.0, true).dropLast(1))
        assertEquals(listOf(Sample(z + 3L * h, 2.0)), addSample(old, t0.plus(Duration.ofHours(30)), 3.0, false).dropLast(1))
        // al massimo 400
        val many: List<Sample> = (0 until 500).map { Sample(z + it * 60_000L, it.toDouble()) }
        val capped = addSample(many, t0.plus(Duration.ofHours(10)), 600.0, true)
        assertEquals(400, capped.size)
        assertEquals(600.0, capped.last().u, 0.0)
        // un valore non finito non entra
        assertEquals(listOf(Sample(z, 1.0)), addSample(listOf(Sample(z, 1.0)), t0.plusSeconds(300), Double.NaN, true))
    }

    /** Una settimana di controlli ogni 15 min: [usage] = punti aggiunti nel passo, [checking] = acceso. */
    private fun simulate(reset: Instant, usage: (java.time.ZonedDateTime) -> Double, checking: (java.time.ZonedDateTime) -> Boolean,
                         settings: AlertSettings): Pair<List<Alert>, Double> {
        var st: Map<String, WindowState> = emptyMap()
        var t: Instant = reset.minus(week7)
        var u = 0.0
        val out: MutableList<Alert> = mutableListOf()
        while (t.isBefore(reset)) {
            val z = t.atZone(utc)
            u = minOf(100.0, u + usage(z))
            if (checking(z)) {
                val r = evaluate(listOf(week(Math.round(u * 10.0) / 10.0, reset)), settings, st, t, utc)
                out += r.first
                st = r.second
            }
            t = t.plus(Duration.ofMinutes(15))
        }
        return Pair(out, u)
    }

    private fun weekday(z: java.time.ZonedDateTime): Boolean = z.dayOfWeek.value <= 5

    @Test fun gapInHistoryGivesNoFalseAlert() {
        // PC acceso solo lun-ven 8-19; uso lun-ven 9-18 a 1,8 punti l'ora; il reset è gio 17:00.
        // Prima lo storico si fermava alle ultime 26 h: lunedì alle 14 il ritmo di poche ore di lavoro valeva per
        // tutta la settimana e partiva un avviso «finisci prima del reset» falso (si arriva all'81%).
        val reset: Instant = Instant.parse("2026-11-26T17:00:00Z")
        val (alerts, final) = simulate(reset, { z -> if (weekday(z) && z.hour in 9..17) 0.45 else 0.0 },
            { z -> weekday(z) && z.hour in 8..18 }, AlertSettings(thresholdsLong = emptyList(), dailyEnabled = false))
        assertEquals(81.0, final, 1e-6)
        assertTrue(alerts.none { it.key.endsWith(":forecast") })
        // il ritmo dopo il fine settimana copre tutto il buco e lo dice
        val mon: Instant = Instant.parse("2026-11-23T14:00:00Z")
        var samples: List<Sample> = emptyList()
        var t: Instant = Instant.parse("2026-11-19T17:00:00Z")
        var u = 0.0
        while (!t.isAfter(mon)) {
            val z = t.atZone(utc)
            if (weekday(z) && z.hour in 9..17) u += 0.45
            if (weekday(z) && z.hour in 8..18) samples = addSample(samples, t, Math.round(u * 10.0) / 10.0, true)
            t = t.plus(Duration.ofMinutes(15))
        }
        val wf = enrichWindow(week(Math.round(u * 10.0) / 10.0, reset), WindowState(samples = samples), 7, mon, utc)
        assertEquals(67.25, wf.recentHours!!, 1e-9)   // da ven 18:45 a lun 14:00
        assertTrue(forecastText(wf, mon, utc)!!.startsWith("Al ritmo degli ultimi 3 giorni arrivi al reset di gio 17:00"))
    }

    @Test fun sundayUseDoesNotCountWithWorkDays() {
        // lun-ven, sempre acceso: uso lun-ven 9-18 (1,2 punti l'ora) e un po' la domenica 10-14.
        // Gli aumenti della domenica non vanno nel ritmo per ora di uso: lunedì mattina nessun avviso falso.
        val reset: Instant = Instant.parse("2026-11-26T17:00:00Z")
        val (alerts, final) = simulate(reset,
            { z -> if (weekday(z) && z.hour in 9..17) 0.3 else if (z.dayOfWeek.value == 7 && z.hour in 10..13) 0.5 else 0.0 },
            { true }, AlertSettings(thresholdsLong = emptyList(), dailyEnabled = false, workDays = 5))
        assertEquals(62.0, final, 1e-6)
        assertTrue(alerts.none { it.key.endsWith(":forecast") })
    }

    @Test fun mondayAfterWeekendWithWorkDaysNoFalseAlert() {
        // lun-ven, uso 9-18 a 2,1 punti l'ora, PC acceso giorno e notte nei feriali e spento nel fine settimana;
        // reset gio 17:00. Con 6 h di uso bastanti, lunedì alle 17 il ritmo di una sola giornata di lavoro valeva per
        // tutte le ore di uso rimaste e partiva un avviso falso (si arriva al 94,5%).
        val reset: Instant = Instant.parse("2026-11-26T17:00:00Z")
        val (alerts, final) = simulate(reset, { z -> if (weekday(z) && z.hour in 9..17) 2.1 * 0.25 else 0.0 },
            { z -> weekday(z) }, AlertSettings(thresholdsLong = emptyList(), dailyEnabled = false, workDays = 5))
        assertEquals(94.5, final, 1e-6)
        assertTrue(alerts.none { it.key.endsWith(":forecast") })
    }

    @Test fun strongStartThenSlowerNoAlertThanksToRecentPace() {
        // 25% nelle prime 12 ore (avviso sul ritmo), poi rallenti: 30% 24 ore dopo.
        // Il ritmo medio direbbe 140% al reset; quello delle ultime 24 h (+5 punti) 58%: nessun avviso.
        // (Se il 30% arriva solo 12 ore dopo, i dati sono meno di 20 h e vale il ritmo medio:
        // lo prova PrevisioneTest.earlyPaceDoesNotBlockForecast.)
        val s = AlertSettings(thresholdsLong = emptyList(), dailyEnabled = false)
        val (a1, st1) = evaluate(listOf(week(25.0)), s, emptyMap(), start.plus(Duration.ofHours(12)), utc)
        assertEquals(listOf("claude:seven_day:pace"), a1.map { it.key })
        val now: Instant = start.plus(Duration.ofHours(36))
        val (a2, st2) = evaluate(listOf(week(30.0)), s, st1, now, utc)
        assertTrue(a2.isEmpty())
        assertNotNull(forecastAlert(week(30.0), now, utc, 10))   // senza storico avviserebbe
        val wf = enrichWindow(week(30.0), st2["claude:seven_day"], 7, now, utc)
        assertEquals("Al ritmo delle ultime 24 h arrivi al reset di lun 00:00 con circa il 58%: nessun problema", forecastText(wf, now, utc))
    }

    @Test fun noRecentPaceWithoutLength() {
        // Crediti del piano di Perplexity: reset ma durata ignota → nessuna previsione propria, anche con lo storico
        val w = UsageWindow("perplexity", "perplexity:recurring", "Crediti del piano", 40.0, start.plus(Duration.ofDays(20)), null)
        var samples: List<Sample> = emptyList()
        for (m in 0L..(25L * 60L) step 15L) samples = addSample(samples, start.plus(Duration.ofMinutes(m)), 30.0 + 10.0 * m / 1500.0, true)
        val now: Instant = start.plus(Duration.ofHours(25))
        val wf = enrichWindow(w, WindowState(samples = samples), 7, now, utc)
        assertNull(wf.recentPerHour)
        assertNull(forecast(w.copy(recentPerHour = 5.0), now, utc))
        assertNull(forecastText(wf, now, utc))
        assertNull(forecastAlert(wf, now, utc))
        val (alerts, _) = evaluate(listOf(w), AlertSettings(thresholdsLong = emptyList(), dailyEnabled = false),
            mapOf(w.key to WindowState(resetsAt = w.resetsAt.toString(), samples = samples)), now, utc)
        assertTrue(alerts.isEmpty())
    }

    @Test fun newWindowStartsWithEmptyHistory() {
        val w = week(50.0)
        val (_, st) = evaluate(listOf(w), AlertSettings(), mapOf(w.key to WindowState(resetsAt = reset.minus(week7).toString(),
            samples = weekSamples(19.0))), half, utc)
        assertEquals(listOf(Sample(half.toEpochMilli(), 50.0)), st[w.key]!!.samples)
        val (_, st2) = evaluate(listOf(w), AlertSettings(), st, half.plus(Duration.ofMinutes(15)), utc)
        assertEquals(2, st2[w.key]!!.samples.size)
    }

    @Test fun samplesJson() {
        val ws = WindowState(resetsAt = reset.toString(), samples = listOf(Sample(1L, 2.5), Sample(2L, 3.0)))
        assertEquals(ws.samples, stateFromJson(stateToJson(mapOf("claude:seven_day" to ws)))["claude:seven_day"]!!.samples)
        val bad = """{"claude:seven_day":{"samples":[[1,"x"],[2],["3",4],[5,6.5],[7,null],"z",[8.5,1],[9,1e400]]}}"""
        assertEquals(listOf(Sample(5L, 6.5)), stateFromJson(bad)["claude:seven_day"]!!.samples)
        assertEquals(emptyList<Sample>(), stateFromJson("""{"claude:seven_day":{"samples":"no"}}""")["claude:seven_day"]!!.samples)
        // le finestre salvate per schermata e widget tengono ritmo recente e giorni di uso
        val wf = week(40.0).copy(recentPerHour = 0.75, recentHours = 67.25, workDays = 5)
        val back: UsageWindow = windowsFromJson(windowsToJson(listOf(wf))).single()
        assertEquals(0.75, back.recentPerHour!!, 0.0)
        assertEquals(67.25, back.recentHours!!, 0.0)
        assertEquals(5, back.workDays)
        val odd = windowsToJson(listOf(wf)).replace("\"work_days\":5", "\"work_days\":9")
        assertEquals(7, windowsFromJson(odd).single().workDays)
    }

    @Test fun criticalWithinOneHour() {
        val base = week(40.0, half.plus(Duration.ofDays(4)))
        val soon = base.copy(vendorRunsOutAt = half.plus(Duration.ofMinutes(59)))
        assertTrue(forecastAlert(soon, half, utc)!!.critical)
        val later = base.copy(vendorRunsOutAt = half.plus(Duration.ofMinutes(60)))
        assertFalse(forecastAlert(later, half, utc)!!.critical)
    }
}
