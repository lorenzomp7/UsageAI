package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.ZoneOffset

/**
 * Avvisi e righe in più della quarta tornata (B2): dato fermo (7), scadenza dei reset di Codex (46), prossimi
 * reset (49), riserva (43), molto spazio (58), riepilogo del lunedì (44), intervallo della previsione (55).
 * Stessi casi di windows/tests/test_avvisi_piu.py.
 */
class AvvisiPiuTest {
    private val now: Instant = Instant.parse("2026-11-27T12:00:00Z")
    private val utc = ZoneOffset.UTC

    private fun session(util: Double, resetsAt: Instant?, key: String = "claude:five_hour", provider: String = "claude") =
        UsageWindow(provider, key, "Sessione 5 ore", util, resetsAt, Duration.ofHours(5))

    private fun week(util: Double, resetsAt: Instant?, key: String = "claude:seven_day", provider: String = "claude") =
        UsageWindow(provider, key, "Settimana", util, resetsAt, Duration.ofDays(7))

    private fun min(n: Long): Duration = Duration.ofMinutes(n)
    private fun h(n: Long): Duration = Duration.ofHours(n)

    // ---------- mod. 7: dato fermo ----------

    private val minAge: Long = 2 * CHECK_INTERVAL_MS

    @Test fun staleText() {
        assertEquals("dato di 45 min fa", staleDataText(now.minus(min(45)), now, minAge, utc))
        assertEquals("dato di 2 h fa", staleDataText(now.minus(h(2)).minus(min(59)), now, minAge, utc))
        assertEquals("dato di 47 h fa", staleDataText(now.minus(h(47)).minus(min(59)), now, minAge, utc))
        assertEquals("dato del 25/11 10:00", staleDataText(now.minus(h(50)), now, minAge, utc))
        assertNull(staleDataText(now.minus(min(29)), now, minAge, utc))
        assertNull(staleDataText(null, now, minAge, utc))
        assertNull(staleDataText(now.plus(min(40)), now, minAge, utc))   // orologio indietro
        assertEquals(30L * 60_000L, minAge)
    }

    @Test fun windowHasErrorForServiceAndExtraAccount() {
        val w = session(40.0, now)
        assertTrue(windowHasError(w, setOf("claude")))
        assertFalse(windowHasError(w, setOf("codex")))
        val extra = session(40.0, now, key = "claude:@2:five_hour")
        assertTrue(windowHasError(extra, setOf("claude:@2")))
        assertFalse(windowHasError(extra, setOf("claude")))   // l'errore del principale non tocca l'account in più
        assertFalse(windowHasError(w, setOf("claude:@2")))
    }

    @Test fun fetchedAtJson() {
        val w = week(63.0, now.plus(h(30))).copy(fetchedAt = now)
        val back = windowsFromJson(windowsToJson(listOf(w))).single()
        assertEquals(now, back.fetchedAt)
        assertTrue(windowsToJson(listOf(w)).contains("\"fetched_at\":\"2026-11-27T12:00:00Z\""))
        val old = """[{"provider":"claude","key":"claude:seven_day","label":"Settimana","utilization":10.0}]"""
        assertNull(windowsFromJson(old).single().fetchedAt)
    }

    // ---------- mod. 46: scadenza dei reset di Codex ----------

    /** I test girano in android/app: le fixture stanno nella cartella fixtures/ della repo. */
    private fun fixture(path: String): String =
        listOf(File("../../fixtures/$path"), File("../fixtures/$path"), File("fixtures/$path")).first { it.exists() }.readText()

    private val resetJson: String get() = fixture("codex/wham-reset-credits.CodexRateLimitResetCreditsTests_swift.json")

    @Test fun codexResetFirstExpirySkipsExpiredAndUnknown() {
        val july1 = Instant.parse("2026-07-01T00:00:00Z")
        // salta quella già scaduta (17/06) e lo stato sconosciuto (10/07): la prima è il 12/07
        assertEquals(Instant.parse("2026-07-12T04:03:43.263391Z"), codexResetFirstExpiry(resetJson, july1))
        assertNull(codexResetFirstExpiry(resetJson, Instant.parse("2026-08-01T00:00:00Z")))   // nessuna valida
        assertNull(codexResetFirstExpiry("""{"credits":[{"status":"available","expires_at":"2026-07-12T00:00:00Z"}],"available_count":-1}""", july1))
        assertNull(codexResetFirstExpiry("""{"credits":[]}""", july1))
        assertNull(codexResetFirstExpiry("non json", july1))
    }

    @Test fun withCodexResetExpiryRewritesOnlyResetsRow() {
        val exp = Instant.parse("2026-12-12T10:00:00Z")
        val resets = UsageWindow("codex", "codex:resets", "Reset dei limiti disponibili", 0.0, null, null, note = "1")
        val credits = UsageWindow("codex", "codex:credits", "Crediti ChatGPT", 0.0, null, null, note = "5 rimasti")
        val out = withCodexResetExpiry(listOf(session(10.0, now, key = "codex:primary_window", provider = "codex"), resets, credits), exp, utc)
        val r = out.single { it.key == "codex:resets" }
        assertEquals("1 (il primo scade il 12/12)", r.note)
        assertEquals(exp, r.expiresAt)
        assertEquals(credits, out.single { it.key == "codex:credits" })
        assertNull(out.single { it.key == "codex:primary_window" }.expiresAt)
        assertEquals(listOf(resets), withCodexResetExpiry(listOf(resets), null, utc))
    }

    @Test fun codexResetsUseExpiryAlert() {
        val exp = now.plus(h(70))
        val resets = withCodexResetExpiry(
            listOf(UsageWindow("codex", "codex:resets", "Reset dei limiti disponibili", 0.0, null, null, note = "1")), exp, utc)
        val (alerts, keys) = expiryAlerts(resets, now, true, emptySet())
        val a = alerts.single()
        assertEquals("ChatGPT/Codex: reset dei limiti disponibili", a.title)
        assertEquals("1 (il primo scade il 30/11) (tra 2 g 22 h). Usali prima che scadano.", a.text)
        assertEquals(setOf("codex:resets:${exp.epochSecond}"), keys)
        assertTrue(expiryAlerts(resets, now, false, emptySet()).first.isEmpty())   // interruttore spento
    }

    // ---------- mod. 49: prossimi reset ----------

    /** now = ven 27/11 12:00 UTC. */
    private fun fiveServices(): List<UsageWindow> = listOf(
        session(82.0, Instant.parse("2026-11-27T15:00:00Z")),                                       // oggi 15:00
        week(40.0, now.plus(Duration.ofHours(21)), key = "codex:week", provider = "codex"),          // domani 09:00
        session(10.0, now.plus(Duration.ofDays(5)), key = "cursor:s", provider = "cursor"),          // mer 02/12 12:00
        session(5.0, now.plus(Duration.ofDays(5)).plus(h(2)), key = "kimi:s", provider = "kimi"),    // mer 02/12 14:00
        week(50.0, now.minus(h(1)), key = "copilot:old", provider = "copilot"),                      // passato
        week(60.0, now.plus(Duration.ofDays(8)), key = "gemini:far", provider = "gemini"),           // oltre 7 giorni
        UsageWindow("codex", "codex:resets", "Reset dei limiti disponibili", 0.0, now.plus(h(1)), null, note = "1"),
    )

    @Test fun upcomingResetsGroupedByDay() {
        val groups = upcomingResets(fiveServices(), now, utc)
        assertEquals(listOf("Oggi", "Domani", "mer 02/12"), groups.map { it.first })
        assertEquals(listOf("15:00 · Claude · Sessione 5 ore (82%)"), groups[0].second.map { it.text })
        assertEquals(listOf("09:00 · ChatGPT/Codex · Settimana (40%)"), groups[1].second.map { it.text })
        assertEquals(listOf("12:00 · Cursor · Sessione 5 ore (10%)", "14:00 · Kimi Code · Sessione 5 ore (5%)"),
            groups[2].second.map { it.text })
    }

    @Test fun upcomingResetsLimitsAndEmpty() {
        val many = (0 until 30).map { session(1.0, now.plus(min(10L + it)), key = "claude:s$it") }
        assertEquals(20, upcomingResets(many, now, utc).sumOf { it.second.size })
        assertTrue(upcomingResets(emptyList(), now, utc).isEmpty())
    }

    // ---------- mod. 43: riserva settimanale ----------

    private val resetW: Instant = now.plus(Duration.ofDays(2))

    private fun reserve(util: Double, notified: Set<String> = emptySet(), pct: Int = 20, at: Instant = now) =
        reserveAlerts(listOf(week(util, resetW)), pct, notified, at, utc)

    @Test fun reserveAlertsAt75Then80Once() {
        var (alerts, keys) = reserve(74.9)
        assertTrue(alerts.isEmpty())
        reserve(75.0, keys).let { alerts = it.first; keys = it.second }
        assertEquals(listOf("Claude · Settimana: 5% prima della riserva"), alerts.map { it.title })
        assertEquals("Sei al 75%: la riserva del 20% parte dall'80%. reset dom 12:00 (tra 2 g 0 h)", alerts[0].text)
        assertTrue(reserve(77.0, keys).first.isEmpty())
        reserve(81.0, keys).let { alerts = it.first; keys = it.second }
        assertEquals(listOf("Claude · Settimana: sei nella riserva"), alerts.map { it.title })
        assertEquals("Sei all'81%: oltre questo punto usi il 20% tenuto per le emergenze. reset dom 12:00 (tra 2 g 0 h)",
            alerts[0].text)
        assertTrue(reserve(90.0, keys).first.isEmpty())
    }

    @Test fun reserveJumpGivesOnlyInside() {
        val keys = reserve(70.0).second
        val (alerts, next) = reserve(85.0, keys)
        assertEquals(listOf("Claude · Settimana: sei nella riserva"), alerts.map { it.title })
        assertTrue(next.any { it.contains(":riserva205:") })
    }

    @Test fun reserveKeysLeaveAfterResetAndOffCases() {
        val keys = reserve(81.0).second
        assertEquals(2, keys.size)
        val later = resetW.plus(min(1))
        val (alerts, next) = reserveAlerts(listOf(week(5.0, resetW.plus(Duration.ofDays(7)))), 20, keys, later, utc)
        assertTrue(alerts.isEmpty())
        assertTrue(next.isEmpty())
        assertTrue(reserve(95.0, pct = 0).first.isEmpty())
        assertTrue(reserveAlerts(listOf(session(95.0, now.plus(h(5)))), 20, emptySet(), now, utc).first.isEmpty())
    }

    /** Kimi (reset_in) e Gemini (pagina): il reset «adesso + durata» si sposta a ogni controllo. Un avviso solo. */
    @Test fun reserveMovingResetAlertsOnce() {
        for (checks in listOf(4, 8)) {
            var keys: Set<String> = emptySet()
            var n = 0
            var last: Instant = now
            for (i in 0 until checks) {
                val t: Instant = now.plus(min(15L * i))
                last = t.plus(Duration.ofDays(3)).plus(h(20))
                val (alerts, next) = reserveAlerts(listOf(week(85.0, last, key = "kimi:weekly", provider = "kimi")), 20, keys, t, utc)
                n += alerts.size
                keys = next
            }
            assertEquals("controlli $checks", 1, n)
            assertEquals(2, keys.size)
            assertTrue(keys.all { it.endsWith(":${last.epochSecond}") })
        }
        val keys = reserve(85.0).second   // oltre 30 minuti è un'altra finestra
        val other = reserveAlerts(listOf(week(85.0, resetW.plus(min(31)))), 20, keys, now, utc).first
        assertEquals(listOf("Claude · Settimana: sei nella riserva"), other.map { it.title })
    }

    @Test fun reserveKeyHasTheReserveSoChangingItRearms() {
        var (alerts, keys) = reserve(72.0, pct = 30)
        assertEquals(listOf("Claude · Settimana: sei nella riserva"), alerts.map { it.title })
        assertEquals(setOf("claude:seven_day:riserva30:${resetW.epochSecond}", "claude:seven_day:riserva305:${resetW.epochSecond}"), keys)
        reserve(86.0, keys, pct = 10, at = now.plus(h(1))).let { alerts = it.first; keys = it.second }
        assertEquals(listOf("Claude · Settimana: 5% prima della riserva"), alerts.map { it.title })
        reserve(91.0, keys, pct = 10, at = now.plus(h(2))).let { alerts = it.first; keys = it.second }
        assertEquals(listOf("Claude · Settimana: sei nella riserva"), alerts.map { it.title })
    }

    @Test fun reserveRearmsAfterTrueDropButNotDuringSuspectDrop() {
        val keys = reserve(85.0).second
        val kept = reserveAlerts(listOf(week(0.0, resetW)), 20, keys, now, utc, suspicious = setOf("claude:seven_day")).second
        assertEquals(keys, kept)
        val (alerts, next) = reserve(40.0, keys)
        assertTrue(alerts.isEmpty())
        assertTrue(next.isEmpty())
        assertEquals(listOf("Claude · Settimana: 5% prima della riserva"), reserve(76.0, next).first.map { it.title })
    }

    @Test fun reserveLineText() {
        assertEquals("Riserva 20%: libera fino all'80% (ora 63%)", reserveLine(week(63.0, resetW), 20))
        assertEquals("Sei nella riserva: 84% (libera fino all'80%)", reserveLine(week(84.0, resetW), 20))
        assertEquals("Riserva 30%: libera fino al 70% (ora 63%)", reserveLine(week(63.0, resetW), 30))
        assertNull(reserveLine(week(63.0, resetW), 0))
        assertNull(reserveLine(session(63.0, now.plus(h(5))), 20))
        assertEquals(listOf(0, 10, 20, 30), RESERVE_OPTIONS)
    }

    // ---------- mod. 58: molto spazio nella sessione ----------

    private fun roomy(util: Double, elapsedMin: Long = 180, notified: Set<String> = emptySet(), quiet: QuietHours = QuietHours()) =
        roomyAlerts(listOf(session(util, now.plus(h(5)).minus(min(elapsedMin)))), notified, now, quiet, utc)

    @Test fun roomyAlertOnceAfterHalfSession() {
        val (alerts, keys) = roomy(10.0)
        assertEquals(listOf("Claude · Sessione 5 ore: molto spazio"), alerts.map { it.title })
        assertEquals("Solo il 10% usato e mancano 2 h al reset.", alerts[0].text)
        assertTrue(alerts[0].key.endsWith(":spazio"))
        assertEquals(setOf(alerts[0].key), keys)
        assertTrue(roomy(10.0, notified = keys).first.isEmpty())
        assertEquals("Solo l'8% usato e mancano 2 h 10 min al reset.", roomy(8.0, elapsedMin = 170).first.single().text)
    }

    @Test fun roomyNoAlertCases() {
        assertTrue(roomy(30.0).first.isEmpty())
        assertTrue(roomy(10.0, elapsedMin = 120).first.isEmpty())
        assertTrue(roomy(10.0, quiet = QuietHours(true, 11, 13)).first.isEmpty())   // now = 12:00 UTC
        assertTrue(roomyAlerts(listOf(week(1.0, now.plus(h(24)))), emptySet(), now, QuietHours(), utc).first.isEmpty())
        val keys = roomy(10.0).second
        assertTrue(roomyAlerts(emptyList(), keys, now.plus(h(3)), QuietHours(), utc).second.isEmpty())
        assertEquals(15.0, ROOMY_MAX_PCT, 0.0)
    }

    @Test fun roomyMovingResetAlertsOnce() {
        var keys: Set<String> = emptySet()
        var n = 0
        for (i in 0 until 4) {
            val t: Instant = now.plus(min(15L * i))
            val w = UsageWindow("gemini", "gemini:s", "Sessione 5 ore", 5.0, t.plus(h(2)), Duration.ofHours(5))
            val (alerts, next) = roomyAlerts(listOf(w), keys, t, QuietHours(), utc)
            n += alerts.size
            keys = next
        }
        assertEquals(1, n)
        assertEquals(1, keys.size)
    }

    @Test fun roomySkippedDuringSuspectDrop() {
        val (alerts, keys) = roomyAlerts(listOf(session(0.0, now.plus(h(2)))), emptySet(), now, QuietHours(), utc,
            suspicious = setOf("claude:five_hour"))
        assertTrue(alerts.isEmpty())
        assertTrue(keys.isEmpty())
    }

    @Test fun infoChannel() {
        assertEquals("info", alertChannelOf("riepilogo:2026-W49:riepilogo"))
        assertEquals("info", alertChannelOf("claude:five_hour:1764583200:spazio"))
        assertEquals("unused", alertChannelOf("claude:five_hour:unused"))
        assertEquals("alerts", alertChannelOf("claude:five_hour:pace"))
        assertEquals("info", groupChannelOf(listOf("info", "unused")))
        assertEquals("unused", groupChannelOf(listOf("unused")))
        assertEquals("alerts", groupChannelOf(listOf("info", "alerts")))
        assertEquals("alerts", groupChannelOf(emptyList()))
    }

    // ---------- mod. 44: riepilogo del lunedì ----------

    private val rome: ZoneId = ZoneId.of("Europe/Rome")

    private fun romeAt(y: Int, mo: Int, d: Int, hh: Int, mm: Int = 0): Instant = ZonedDateTime.of(y, mo, d, hh, mm, 0, 0, rome).toInstant()

    @Test fun weeklySummaryDueOnlyMondayMorning() {
        val q = QuietHours()
        assertEquals("2026-W49", weeklySummaryDue(romeAt(2026, 11, 30, 8, 30), null, q, rome))
        assertEquals("2026-W49", weeklySummaryDue(romeAt(2026, 11, 30, 9, 59), null, q, rome))
        assertEquals("2026-W49", weeklySummaryDue(romeAt(2026, 11, 30, 10, 1), null, q, rome))   // rev. 6: dalle 8
        assertNull(weeklySummaryDue(romeAt(2026, 11, 30, 7, 59), null, q, rome))
        assertNull(weeklySummaryDue(romeAt(2026, 12, 1, 8, 30), null, q, rome))             // martedì
        assertNull(weeklySummaryDue(romeAt(2026, 11, 30, 8, 30), "2026-W49", q, rome))       // già mandato
        assertEquals("2026-W49", weeklySummaryDue(romeAt(2026, 11, 30, 8, 30), "2026-W48", q, rome))
        assertNull(weeklySummaryDue(romeAt(2026, 11, 30, 8, 30), null, QuietHours(true, 23, 9), rome))
    }

    private fun weekPoints(): List<Punto> {
        fun p(d: Int, hh: Int, key: String, u: Double) = Punto(romeAt(2026, 11, d, hh).epochSecond, key, u, null)
        val c = "claude:seven_day"
        val x = "codex:secondary_window"
        return listOf(p(22, 20, c, 20.0), p(23, 12, c, 30.0), p(24, 12, c, 50.0), p(25, 12, c, 60.0), p(26, 12, c, 76.0),
            p(27, 12, c, 80.0), p(28, 12, c, 92.0), p(29, 12, c, 85.0), p(30, 8, c, 86.0),   // lunedì 30: settimana nuova
            p(23, 10, x, 10.0), p(25, 10, x, 20.0),
            p(24, 10, "claude:five_hour", 50.0))
    }

    @Test fun weeklySummaryText() {
        val at = romeAt(2026, 11, 30, 8, 30)
        val windows = listOf(session(10.0, at.plus(h(5))), week(86.0, at.plus(Duration.ofDays(3))),
            week(20.0, at.plus(Duration.ofDays(3)), key = "codex:secondary_window", provider = "codex"),
            week(5.0, at.plus(Duration.ofDays(3)), key = "cursor:week", provider = "cursor"))
        val a = weeklySummary(weekPoints(), windows, at, rome)!!
        assertEquals("riepilogo:2026-W49:riepilogo", a.key)
        assertEquals("UsageAI: la tua settimana", a.title)
        assertEquals("Claude · Settimana: picco 92%, fine 85%, 2 giorni sopra la quota; " +
            "ChatGPT/Codex · Settimana: picco 20%, fine 20%, nessun giorno sopra la quota", a.text)
        assertNull(weeklySummary(emptyList(), windows, at, rome))
        assertEquals("info", alertChannelOf(a.key))
    }

    /** 60 → 0 → 60 → 61 con lo stesso reset: il giorno dopo il calo difettoso conta 1 punto, non 61. */
    @Test fun weeklySummaryCountsRiseOverPeakNotAfterBadDrop() {
        val at = romeAt(2026, 11, 30, 8, 30)
        val reset: Long = at.plus(Duration.ofDays(3)).epochSecond
        fun p(d: Int, hh: Int, u: Double) = Punto(romeAt(2026, 11, d, hh).epochSecond, "claude:seven_day", u, reset)
        val pts = listOf(p(23, 9, 0.0), p(24, 9, 60.0), p(25, 9, 0.0), p(25, 10, 60.0), p(26, 9, 61.0))
        assertEquals("Claude · Settimana: picco 61%, fine 61%, 1 giorno sopra la quota",
            weeklySummary(pts, listOf(week(61.0, at.plus(Duration.ofDays(3)))), at, rome)!!.text)
    }

    /** Lun-ven (finestre già arricchite con workDays = 5): +17% al giorno sta sotto la quota del 20%. */
    @Test fun weeklySummaryUsesWorkDaysOfTheWindow() {
        val at = romeAt(2026, 11, 30, 8, 30)
        val reset: Instant = at.plus(Duration.ofDays(4))
        val startS: Long = reset.minus(Duration.ofDays(7)).epochSecond
        val pts = mutableListOf<Punto>()
        var u = 0.0
        for (d in 23..27) {
            pts += Punto(romeAt(2026, 11, d, 9).epochSecond, "claude:seven_day", u, startS)
            u += 17.0
            pts += Punto(romeAt(2026, 11, d, 17).epochSecond, "claude:seven_day", u, startS)
        }
        val w = week(10.0, reset)
        assertEquals("Claude · Settimana: picco 85%, fine 85%, nessun giorno sopra la quota",
            weeklySummary(pts, listOf(w.copy(workDays = 5)), at, rome)!!.text)
        assertTrue(weeklySummary(pts, listOf(w), at, rome)!!.text.endsWith("5 giorni sopra la quota"))
    }

    // ---------- mod. 55: intervallo della previsione ----------

    private val base: DoubleArray = DoubleArray(24).also { b ->
        listOf(9, 10, 11, 12).forEach { b[it] = 0.6 }
        listOf(14, 15, 16, 17, 18).forEach { b[it] = 0.8 }
        listOf(20, 21, 22).forEach { b[it] = 0.3 }
    }
    private val start: Instant = Instant.parse("2026-10-01T00:00:00Z")   // giovedì; reset settimanali da qui
    private val key7 = "claude:seven_day"

    private class Sim(val points: List<Punto>, val uses: Map<Long, Double>, val finals: Map<Long, Double>)

    /**
     * Una misura all'ora per [days] giorni (l'uso all'istante della misura; l'aumento dell'ora h arriva nella misura
     * delle h+1): profilo orario con rumore (fattore del giorno e dell'ora, seme fisso), reset ogni 7 giorni.
     */
    private fun simulate(days: Int = 60, seed: Long = 7): Sim {
        val rnd = java.util.Random(seed)
        fun uniform(a: Double, b: Double): Double = a + (b - a) * rnd.nextDouble()
        val points = mutableListOf<Punto>()
        val uses = HashMap<Long, Double>()
        val finals = HashMap<Long, Double>()
        var u = 0.0
        for (d in 0 until days) {
            val factor = uniform(0.5, 1.5)
            for (hh in 0 until 24) {
                val t: Instant = start.plus(Duration.ofDays(d.toLong())).plus(h(hh.toLong()))
                val reset: Instant = start.plus(Duration.ofDays(7L * (d / 7 + 1)))
                if (t == reset.minus(Duration.ofDays(7))) u = 0.0
                uses[t.epochSecond] = u
                points += Punto(t.epochSecond, key7, Math.round(u * 10.0) / 10.0, reset.epochSecond)
                u += base[hh] * factor * uniform(0.7, 1.3)
                finals[reset.epochSecond] = u
            }
        }
        return Sim(points, uses, finals)
    }

    @Test fun forecastRangeCoversTruth80Percent() {
        val sim = simulate()
        val rnd = java.util.Random(3)
        var hits = 0
        for (i in 0 until 20) {
            val day: Long = 36L + (i * 13L) / 20L
            val t: Instant = start.plus(Duration.ofDays(day)).plus(h(rnd.nextInt(24).toLong()))
            val reset: Instant = start.plus(Duration.ofDays(7L * (day / 7 + 1)))
            val nowU: Double = sim.uses.getValue(t.epochSecond)
            val truth: Double = sim.finals.getValue(reset.epochSecond)
            val r = forecastRange(sim.points, week(nowU, reset), t, utc)!!
            assertTrue(r.first <= r.second)
            if (truth >= r.first - 0.5 && truth <= r.second + 0.5) hits++
        }
        assertTrue("dentro l'intervallo: $hits su 20", hits >= 16)
    }

    @Test fun forecastRangeNeeds14DaysAndLongWindow() {
        val short = simulate(days = 14)
        val t: Instant = start.plus(Duration.ofDays(13)).plus(h(12))
        assertEquals(13, hourlyProfiles(short.points, key7, t, utc).size)
        assertNull(forecastRange(short.points, week(10.0, start.plus(Duration.ofDays(14))), t, utc))
        val ok = simulate(days = 20)
        val t2: Instant = start.plus(Duration.ofDays(19)).plus(h(12))
        assertTrue(forecastRange(ok.points, week(10.0, start.plus(Duration.ofDays(21))), t2, utc) != null)
        assertNull(forecastRange(ok.points, session(10.0, t2.plus(h(5)), key = key7), t2, utc))
        assertNull(forecastRange(ok.points, week(10.0, null), t2, utc))
        assertEquals(14, RANGE_MIN_DAYS)
    }

    private fun pt(t: Instant, u: Double, reset: Instant) = Punto(t.epochSecond, key7, u, reset.epochSecond)

    /** 60 → 0 → 60 → 61 a 15 minuti l'uno dall'altro: l'unico aumento dopo il 60 è 1 punto. */
    @Test fun hourlyProfilesRiseOverPeakAfterBadDrop() {
        val reset: Instant = start.plus(Duration.ofDays(7))
        val d: Instant = start.plus(Duration.ofDays(1))
        val pts = listOf(60.0, 0.0, 60.0, 61.0).mapIndexed { i, u -> pt(d.plus(min(15L * i)), u, reset) } +
            (1L..23L).map { pt(d.plus(h(it)), 61.0, reset) }
        val prof = hourlyProfiles(pts, key7, start.plus(Duration.ofDays(3)), utc)
        assertEquals(1, prof.size)
        assertEquals(1.0, prof[0].sum(), 1e-9)
    }

    @Test fun hourlyProfilesSpreadLongGapAndNeed12Hours() {
        val reset: Instant = start.plus(Duration.ofDays(7))
        val d: Instant = start.plus(Duration.ofDays(1))
        val at: Instant = start.plus(Duration.ofDays(3))
        // una misura ogni ora dalle 0 alle 8, poi spento fino alle 20 (+12 punti), poi ogni ora fino a mezzanotte
        val pts = (0L..8L).map { pt(d.plus(h(it)), 10.0, reset) } + (20L..24L).map { pt(d.plus(h(it)), 22.0, reset) }
        val prof = hourlyProfiles(pts, key7, at, utc)
        assertEquals(1, prof.size)
        for (hh in 8 until 20) assertEquals(1.0, prof[0][hh], 1e-9)
        assertEquals(12.0, prof[0].sum(), 1e-9)
        val short = (8L..19L).map { pt(d.plus(h(it)), it.toDouble(), reset) }   // 11 ore coperte: non conta
        assertTrue(hourlyProfiles(short, key7, at, utc).isEmpty())
        assertEquals(1, hourlyProfiles(short + pt(d.plus(h(20)), 20.0, reset), key7, at, utc).size)   // 12 ore: conta
    }

    @Test fun forecastRangeTextArticles() {
        assertEquals("Intervallo probabile al reset: tra il 70% e il 95%", forecastRangeText(70.0 to 95.0))
        assertEquals("Intervallo probabile al reset: tra il 70% e l'80%", forecastRangeText(70.2 to 79.6))
        assertEquals("Intervallo probabile al reset: tra l'8% e l'11%", forecastRangeText(8.0 to 11.0))
        assertEquals("Intervallo probabile al reset: circa il 50%", forecastRangeText(50.0 to 50.2))
    }
}
