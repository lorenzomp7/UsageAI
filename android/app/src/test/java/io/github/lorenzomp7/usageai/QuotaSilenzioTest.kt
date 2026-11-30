package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** Quota non usata (mod. 5) e ore di silenzio (mod. 38). Stessi casi di test_quota_silenzio.py. */
class QuotaSilenzioTest {
    private val now: Instant = Instant.parse("2026-11-27T12:00:00Z")   // venerdì
    private val rome: ZoneId = ZoneId.of("Europe/Rome")

    /** Tutto spento tranne la quota non usata. */
    private fun onlyUnused(enabled: Boolean = true) = AlertSettings(
        shortEnabled = false, thresholdsShort = emptyList(),
        longEnabled = false, thresholdsLong = emptyList(),
        paceEnabled = false, dailyEnabled = false, forecastEnabled = false, resetEnabled = false,
        unusedEnabled = enabled,
    )

    private fun week(util: Double, resetsAt: Instant?) =
        UsageWindow("claude", "claude:seven_day", "Settimana", util, resetsAt, Duration.ofDays(7))

    private fun session(util: Double, resetsAt: Instant?) =
        UsageWindow("claude", "claude:five_hour", "Sessione 5 ore", util, resetsAt, Duration.ofHours(5))

    private fun step(
        state: Map<String, WindowState>, w: UsageWindow, at: Instant, s: AlertSettings = onlyUnused(),
    ): Pair<List<Alert>, Map<String, WindowState>> = evaluate(listOf(w), s, state, at, ZoneOffset.UTC)

    private fun h(n: Long): Duration = Duration.ofHours(n)
    private fun m(n: Long): Duration = Duration.ofMinutes(n)
    private fun rome(y: Int, mo: Int, d: Int, hh: Int, mm: Int): Instant =
        ZonedDateTime.of(y, mo, d, hh, mm, 0, 0, rome).toInstant()

    // ---------- mod. 5: quota non usata ----------

    @Test fun weekAt35PercentTenHoursBeforeResetAlerts() {
        val r = step(emptyMap(), week(35.0, now.plus(h(10))), now)
        assertEquals(1, r.first.size)
        val a = r.first[0]
        assertEquals("claude:seven_day:unused", a.key)
        assertEquals("Claude · Settimana: ancora 65% da usare", a.title)
        assertEquals("Reset ven 22:00 (tra 10 h 0 min). Quello che non usi prima del reset va perso.", a.text)
        assertFalse(a.critical)
        assertTrue(r.second.getValue("claude:seven_day").unusedNotified)
    }

    @Test fun weekAt70PercentNoAlert() {
        assertTrue(step(emptyMap(), week(70.0, now.plus(h(10))), now).first.isEmpty())
    }

    @Test fun oneAlertPerWindowAndAgainInTheNextWindow() {
        val reset = now.plus(h(10))
        var r = step(emptyMap(), week(35.0, reset), now)
        assertEquals(1, r.first.size)
        r = step(r.second, week(36.0, reset), now.plus(h(1)))
        assertTrue(r.first.isEmpty())
        // finestra nuova: a 10 ore dal reset successivo l'avviso può tornare
        val next = reset.plus(Duration.ofDays(7))
        r = step(r.second, week(5.0, next), reset.plus(m(5)))
        assertTrue(r.first.isEmpty())
        assertFalse(r.second.getValue("claude:seven_day").unusedNotified)
        r = step(r.second, week(20.0, next), next.minus(h(10)))
        assertEquals(1, r.first.size)
        assertEquals("Claude · Settimana: ancora 80% da usare", r.first[0].title)
    }

    @Test fun exactlyTwelveHoursAlertsThirteenDoesNot() {
        assertEquals(1, step(emptyMap(), week(35.0, now.plus(h(12))), now).first.size)
        assertTrue(step(emptyMap(), week(35.0, now.plus(h(13))), now).first.isEmpty())
    }

    @Test fun exactlyFortyPercentLeftIsNotEnough() {
        assertTrue(step(emptyMap(), week(60.0, now.plus(h(10))), now).first.isEmpty())
        assertEquals(1, step(emptyMap(), week(59.0, now.plus(h(10))), now).first.size)
    }

    @Test fun sessionThresholds() {
        val r = step(emptyMap(), session(40.0, now.plus(m(50))), now)
        assertEquals(1, r.first.size)
        assertEquals("Claude · Sessione 5 ore: ancora 60% da usare", r.first[0].title)
        assertEquals("claude:five_hour:unused", r.first[0].key)
        assertTrue(step(emptyMap(), session(40.0, now.plus(m(61))), now).first.isEmpty())
        assertTrue(step(emptyMap(), session(55.0, now.plus(m(50))), now).first.isEmpty())
    }

    @Test fun noAlertAfterForecastWhenOffOrWithoutReset() {
        val reset = now.plus(h(10))
        val forecast = mapOf("claude:seven_day" to WindowState(resetsAt = reset.toString(), forecastNotified = true))
        assertTrue(step(forecast, week(35.0, reset), now).first.isEmpty())
        assertTrue(step(emptyMap(), week(35.0, reset), now, onlyUnused(false)).first.isEmpty())
        val info = UsageWindow("cursor", "cursor:credits", "Crediti", 0.0, reset, null, note = "10 €")
        assertNull(unusedAlert(info, now, onlyUnused(), ZoneOffset.UTC))
        assertTrue(step(emptyMap(), week(35.0, null), now).first.isEmpty())
        assertNull(unusedAlert(week(35.0, now.minus(m(1))), now, onlyUnused(), ZoneOffset.UTC))
    }

    @Test fun noAlertOnASuspiciousDropBeforeTheReset() {
        // Risposta difettosa: nella stessa finestra il consumo crolla da 90 a 35 prima del reset.
        val reset = now.plus(h(10))
        val before = mapOf("claude:seven_day" to WindowState(resetsAt = reset.toString(), lastUtil = 90.0))
        for (resetOn in listOf(false, true)) {
            val s = onlyUnused().copy(resetEnabled = resetOn)
            val r = step(before, week(35.0, reset), now, s)
            assertTrue("resetEnabled=$resetOn", r.first.none { it.key.endsWith(":unused") })
            assertFalse(r.second.getValue("claude:seven_day").unusedNotified)
        }
        // Due letture difettose di seguito, con l'avviso di reset spento: l'ultimo consumo vero (90) resta.
        val r1 = step(before, week(35.0, reset), now)
        assertEquals(90.0, r1.second.getValue("claude:seven_day").lastUtil!!, 0.0)
        val r2 = step(r1.second, week(36.0, reset), now.plus(m(15)))
        assertTrue(r2.first.isEmpty())
        assertEquals(90.0, r2.second.getValue("claude:seven_day").lastUtil!!, 0.0)
        // Lettura di nuovo vera (92%): niente calo, l'ultimo consumo si aggiorna e la quota libera è poca.
        val r3 = step(r2.second, week(92.0, reset), now.plus(m(30)))
        assertTrue(r3.first.isEmpty())
        assertEquals(92.0, r3.second.getValue("claude:seven_day").lastUtil!!, 0.0)
        // Un calo piccolo (meno di 30 punti) non è sospetto: con quota libera sufficiente l'avviso arriva.
        val small = mapOf("claude:seven_day" to WindowState(resetsAt = reset.toString(), lastUtil = 50.0))
        assertEquals(listOf("claude:seven_day:unused"), step(small, week(35.0, reset), now).first.map { it.key })
    }

    @Test fun customThresholds() {
        val s = onlyUnused().copy(unusedLongHours = 24, unusedLongPct = 70)
        assertEquals(1, step(emptyMap(), week(25.0, now.plus(h(20))), now, s).first.size)
        assertTrue(step(emptyMap(), week(35.0, now.plus(h(20))), now, s).first.isEmpty())
    }

    @Test fun unusedNotifiedSurvivesJson() {
        val r = step(emptyMap(), week(35.0, now.plus(h(10))), now)
        val back = stateFromJson(stateToJson(r.second))
        assertTrue(back.getValue("claude:seven_day").unusedNotified)
        // stato vecchio senza il campo: false
        assertFalse(stateFromJson("""{"claude:seven_day":{"resets_at":null}}""").getValue("claude:seven_day").unusedNotified)
    }

    // ---------- mod. 38: ore di silenzio ----------

    private val night = QuietHours(enabled = true, startHour = 23, endHour = 7)

    @Test fun isQuietAcrossMidnight() {
        assertTrue(isQuiet(rome(2026, 11, 27, 2, 0), night, rome))
        assertFalse(isQuiet(rome(2026, 11, 27, 7, 0), night, rome))
        assertFalse(isQuiet(rome(2026, 11, 27, 22, 59), night, rome))
        assertTrue(isQuiet(rome(2026, 11, 27, 23, 0), night, rome))
        assertTrue(isQuiet(rome(2026, 11, 27, 12, 0), QuietHours(true, 9, 17), rome))
        assertFalse(isQuiet(rome(2026, 11, 27, 17, 0), QuietHours(true, 9, 17), rome))
        assertFalse(isQuiet(rome(2026, 11, 27, 2, 0), QuietHours(true, 7, 7), rome))
        assertFalse(isQuiet(rome(2026, 11, 27, 2, 0), night.copy(enabled = false), rome))
    }

    @Test fun thresholdAt2IsQueuedAndSummarisedAt7() {
        val alert = Alert("claude:seven_day", "Claude · Settimana: 80% (soglia 75%)", "reset …")
        val r2 = routeAlerts(listOf(alert), emptyList(), rome(2026, 11, 27, 2, 0), night, rome)
        assertTrue(r2.post.isEmpty())
        assertEquals(1, r2.queue.size)
        assertTrue(r2.flushed.isEmpty())
        val r7 = routeAlerts(emptyList(), r2.queue, rome(2026, 11, 27, 7, 0), night, rome)
        assertTrue(r7.post.isEmpty())
        assertTrue(r7.queue.isEmpty())
        assertEquals(1, r7.flushed.size)
        assertEquals(
            "UsageAI: 1 avviso durante le ore di silenzio" to "Claude · Settimana: 80% (soglia 75%)",
            quietSummary(r7.flushed),
        )
        assertNull(quietSummary(emptyList()))
    }

    @Test fun criticalAlertPassesAt2() {
        val crit = Alert("claude:five_hour:forecast", "Finisci prima del reset", "…", critical = true)
        val normal = Alert("claude:seven_day", "Soglia", "…")
        val r = routeAlerts(listOf(crit, normal), emptyList(), rome(2026, 11, 27, 2, 0), night, rome)
        assertEquals(listOf(crit), r.post)
        assertEquals(listOf("claude:seven_day"), r.queue.map { it.key })
    }

    @Test fun outsideQuietHoursEverythingPasses() {
        val a = Alert("claude:seven_day", "Soglia", "…")
        val r = routeAlerts(listOf(a), emptyList(), rome(2026, 11, 27, 12, 0), night, rome)
        assertEquals(listOf(a), r.post)
        assertTrue(r.queue.isEmpty() && r.flushed.isEmpty())
        val off = routeAlerts(listOf(a), emptyList(), rome(2026, 11, 27, 2, 0), night.copy(enabled = false), rome)
        assertEquals(listOf(a), off.post)
    }

    @Test fun queueSameKeyOldItemsAndSummaryLines() {
        val t = rome(2026, 11, 27, 2, 0)
        var r = routeAlerts(listOf(Alert("k", "primo", "")), emptyList(), t, night, rome)
        r = routeAlerts(listOf(Alert("k", "secondo", "")), r.queue, t.plus(m(15)), night, rome)
        assertEquals(1, r.queue.size)
        assertEquals("secondo", r.queue[0].title)
        // più vecchio di 24 ore: scartato
        val old = QueuedAlert("vecchio", "vecchio", "", t.minus(h(25)).toEpochMilli())
        val fresh = QueuedAlert("nuovo", "nuovo", "", t.minus(h(23)).toEpochMilli())
        r = routeAlerts(emptyList(), listOf(old, fresh), t, night, rome)
        assertEquals(listOf("nuovo"), r.queue.map { it.key })
        // alla fine del silenzio esce solo quello ancora valido
        val night1 = QueuedAlert("notte", "notte", "", t.minus(h(1)).toEpochMilli())
        r = routeAlerts(emptyList(), listOf(old, night1), rome(2026, 11, 27, 8, 0), night, rome)
        assertEquals(listOf("notte"), r.flushed.map { it.key })
        // 7 elementi: 5 righe più «…e altri 2»
        val seven = (1..7).map { QueuedAlert("k$it", "Avviso $it", "", t.toEpochMilli()) }
        val (title, text) = quietSummary(seven)!!
        assertEquals("UsageAI: 7 avvisi durante le ore di silenzio", title)
        assertEquals(listOf("Avviso 1", "Avviso 2", "Avviso 3", "Avviso 4", "Avviso 5", "…e altri 2"), text.split("\n"))
    }

    @Test fun dstChangeOctober2026() {
        // 25/10/2026: alle 03:00 di ora legale si torna alle 02:00, quindi le 02:30 ci sono due volte.
        val first = Instant.parse("2026-10-25T00:30:00Z")    // 02:30 ora legale
        val second = Instant.parse("2026-10-25T01:30:00Z")   // 02:30 ora solare
        assertEquals(2, first.atZone(rome).hour)
        assertEquals(2, second.atZone(rome).hour)
        assertTrue(isQuiet(first, night, rome))
        assertTrue(isQuiet(second, night, rome))
        assertFalse(isQuiet(Instant.parse("2026-10-25T06:00:00Z"), night, rome))   // 07:00 ora solare
    }

    @Test fun queuedAlertsRememberTheirWindowAndAreDroppedWhenStale() {
        val t = rome(2026, 11, 27, 2, 0)
        val reset = rome(2026, 11, 27, 9, 0)
        val w = week(80.0, reset)
        val r = routeAlerts(
            listOf(Alert("claude:seven_day:pace", "Veloce", ""), Alert("codex:primary", "Codex", "")),
            emptyList(), t, night, rome, listOf(w),
        )
        assertEquals(listOf("claude:seven_day", null), r.queue.map { it.windowKey })
        assertEquals(listOf(reset.toString(), null), r.queue.map { it.resetsAt })
        // alle 8 il reset delle 9 non è ancora passato: restano tutti e due
        val at8 = rome(2026, 11, 27, 8, 0)
        assertEquals(2, freshQueued(r.queue, emptyMap(), at8).size)
        // alle 10 il reset è passato: l'avviso della settimana non vale più, quello senza finestra resta
        assertEquals(listOf("codex:primary"), freshQueued(r.queue, emptyMap(), rome(2026, 11, 27, 10, 0)).map { it.key })
        // finestra silenziata con lo stesso reset: scartato; silenzio di un'altra finestra: resta
        val muted = muteWindow(emptyMap(), "claude:seven_day", reset.toString())
        assertEquals(listOf("codex:primary"), freshQueued(r.queue, muted, at8).map { it.key })
        val other = muteWindow(emptyMap(), "claude:seven_day", reset.plus(Duration.ofDays(7)).toString())
        assertEquals(2, freshQueued(r.queue, other, at8).size)
    }

    @Test fun expiredCreditsAlertIsDroppedFromTheSummary() {
        // Mod. 52: l'avviso «crediti in scadenza» messo in coda di notte non entra nel riassunto se i crediti
        // sono già scaduti alla fine del silenzio (usa expiresAt della riga). Stessi casi di Windows.
        val t = rome(2026, 11, 27, 2, 0)
        val exp = rome(2026, 11, 27, 6, 30)
        val row = UsageWindow("perplexity", "perplexity:expiring", "Crediti in scadenza", 0.0, null, null,
            note = "4,20 $ scadono il 27/11", expiresAt = exp)
        val key = "perplexity:expiring:${exp.epochSecond}"
        val r = routeAlerts(listOf(Alert(key, "Perplexity: crediti in scadenza", ""), Alert("codex:primary", "Codex", "")),
            emptyList(), t, night, rome, listOf(row))
        assertEquals(listOf("perplexity:expiring", null), r.queue.map { it.windowKey })
        assertEquals(listOf(exp.toString(), null), r.queue.map { it.expiresAt })
        assertEquals(listOf<String?>(null, null), r.queue.map { it.resetsAt })
        assertEquals(2, freshQueued(r.queue, emptyMap(), rome(2026, 11, 27, 6, 29)).size)
        assertEquals(listOf("codex:primary"), freshQueued(r.queue, emptyMap(), rome(2026, 11, 27, 6, 30)).map { it.key })
        val at7 = rome(2026, 11, 27, 7, 0)
        val flushed = routeAlerts(emptyList(), r.queue, at7, night, rome).flushed
        assertEquals("UsageAI: 1 avviso durante le ore di silenzio" to "Codex", quietSummary(freshQueued(flushed, emptyMap(), at7)))
    }

    @Test fun quietQueueJson() {
        val q = listOf(QueuedAlert("claude:seven_day", "Titolo «è»", "testo\nsu due righe", 1_700_000_000_000L))
        assertEquals(q, queueFromJson(queueToJson(q)))
        assertTrue(queueFromJson(null).isEmpty())
        assertTrue(queueFromJson("non json").isEmpty())
        assertTrue(queueFromJson("""[{"key":"x"}]""").isEmpty())
        val withWindow = listOf(QueuedAlert("claude:seven_day:pace", "T", "", 1L, "claude:seven_day", "2026-11-27T08:00:00Z"),
            QueuedAlert("perplexity:expiring:1", "C", "", 1L, "perplexity:expiring", null, "2026-11-29T08:00:00Z"))
        assertEquals(withWindow, queueFromJson(queueToJson(withWindow)))
        // coda salvata prima di questi campi: si legge lo stesso
        assertEquals(listOf(QueuedAlert("k", "T", "", 5L)), queueFromJson("""[{"key":"k","title":"T","text":"","at":5}]"""))
    }
}
