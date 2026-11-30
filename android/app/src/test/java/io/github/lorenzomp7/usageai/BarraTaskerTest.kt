package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Mod. 25 (notifica fissa / Live Update), 39 (percentuali nella barra di stato) e 28 (Tasker e Automate):
 * logica pura di BarraLogic.kt. Ora e zona sempre passate, niente orologio di sistema.
 */
class BarraTaskerTest {
    private val now: Instant = Instant.parse("2026-11-30T13:55:00Z")   // lunedì
    private val utc: ZoneId = ZoneOffset.UTC
    private val five: Duration = Duration.ofHours(5)
    private val week: Duration = Duration.ofDays(7)

    private fun session(provider: String, util: Double, reset: Instant?, key: String = "$provider:five_hour") =
        UsageWindow(provider, key, "Sessione 5 ore", util, reset, five)

    private fun weekly(provider: String, util: Double, reset: Instant? = now.plus(Duration.ofDays(3))) =
        UsageWindow(provider, "$provider:seven_day", "Settimana", util, reset, week)

    private val reset15: Instant = Instant.parse("2026-11-30T15:00:00Z")

    // ---------- mod. 25 ----------

    @Test fun livePickRispettaLaSoglia() {
        assertNull(livePick(listOf(session("claude", 79.9, reset15)), 80, now))
        val w = session("claude", 80.0, reset15)
        assertSame(w, livePick(listOf(w), 80, now))
    }

    @Test fun livePickIgnoraPeriodiLunghiEInformative() {
        assertNull(livePick(listOf(weekly("claude", 95.0)), 80, now))
        val info = UsageWindow("claude", "claude:resets", "Reset disponibili", 99.0, reset15, five, note = "3")
        assertNull(livePick(listOf(info), 80, now))
    }

    @Test fun livePickConResetPassatoONulloDaNull() {
        assertNull(livePick(listOf(session("claude", 90.0, now.minusSeconds(60))), 80, now))
        assertNull(livePick(listOf(session("claude", 90.0, now)), 80, now))
        assertNull(livePick(listOf(session("claude", 90.0, null)), 80, now))
    }

    @Test fun livePickFraDueSessioniSceglieLaPiuCritica() {
        val claude = session("claude", 82.0, reset15)
        val codex = session("codex", 100.0, reset15, key = "codex:primary")   // esaurita: prima di tutte
        assertSame(codex, livePick(listOf(claude, codex), 80, now))
        assertSame(criticalFirst(listOf(claude, codex), now).first(), livePick(listOf(claude, codex), 80, now))
    }

    @Test fun titoloETestoEsatti() {
        val w = session("claude", 82.4, reset15)
        assertEquals("Claude 5 h 82% · reset tra 1 h 05", liveTitle(w, now))
        val w45 = session("claude", 82.4, now.plus(Duration.ofMinutes(45)))
        assertEquals("Claude 5 h 82% · reset tra 45 min", liveTitle(w45, now))
        assertEquals("Claude 5 h 82% · reset in corso", liveTitle(session("claude", 82.4, now), now))
        assertEquals("Claude · Sessione 5 ore · reset lun 15:00 (tra 1 h 5 min)", liveText(w, now, utc))
        // minuti per eccesso: 59 min e 30 s → «60» diventa «1 h 00»
        val w5930 = session("claude", 82.4, now.plusSeconds(59 * 60 + 30))
        assertEquals("Claude 5 h 82% · reset tra 1 h 00", liveTitle(w5930, now))
    }

    @Test fun sessioneBreve() {
        assertEquals("5 h", sessionShort(five))
        assertEquals("30 min", sessionShort(Duration.ofMinutes(30)))
        assertEquals("", sessionShort(null))
        assertEquals("ChatGPT/Codex 91% · reset tra 45 min",
            liveTitle(UsageWindow("codex", "codex:primary", "Sessione", 91.2, now.plus(Duration.ofMinutes(45)), null), now))
    }

    @Test fun avanzamentoEScadenza() {
        assertEquals(82, liveProgress(82.4))
        assertEquals(99, liveProgress(99.6))
        assertEquals(100, liveProgress(150.0))
        assertEquals(0, liveProgress(-3.0))
        assertEquals(0, liveProgress(Double.NaN))
        val ms = liveTimeoutMs(session("claude", 82.0, reset15), now)
        assertEquals(65L * 60 * 1000, ms)
        assertTrue(ms!! > 0)
        assertNull(liveTimeoutMs(session("claude", 82.0, now.minusSeconds(1)), now))
        assertNull(liveTimeoutMs(session("claude", 82.0, null), now))
    }

    // ---------- mod. 39 ----------

    @Test fun numeroDellIcona() {
        assertEquals("72", pinText(72.4))
        assertEquals("99", pinText(99.6))
        assertEquals("100", pinText(100.0))
        assertEquals("120", pinText(120.4))
        assertEquals("999", pinText(5000.0))
        assertEquals("999", pinText(Double.POSITIVE_INFINITY))
        assertEquals("0", pinText(-1.0))
        assertEquals("0", pinText(Double.NaN))
    }

    @Test fun serviziFissati() {
        assertEquals(listOf("claude", "codex", "gemini"), decodePins("claude,codex,claude,xyz,gemini,cursor"))
        assertEquals(emptyList<String>(), decodePins(null))
        assertEquals(emptyList<String>(), decodePins(""))
        assertEquals(listOf("codex"), decodePins(" codex , "))
        assertEquals("codex,claude", encodePins(listOf("codex", "xyz", "claude", "codex")))
        assertEquals(decodePins(encodePins(listOf("gemini", "claude"))), listOf("gemini", "claude"))
    }

    @Test fun sceltaDelleFinestreFissate() {
        val claudeS = session("claude", 40.0, reset15)
        val claudeW = weekly("claude", 70.0)
        val codexS = session("codex", 20.0, reset15, key = "codex:primary")
        val picks = pinPicks(listOf("codex", "gemini", "claude"), listOf(claudeS, claudeW, codexS), now)
        assertEquals(listOf("codex", "gemini", "claude"), picks.map { it.first })
        assertSame(codexS, picks[0].second)
        assertNull(picks[1].second)                                   // nessun dato per Gemini
        assertSame(mostCriticalOf("claude", listOf(claudeS, claudeW, codexS), now), picks[2].second)
    }

    // ---------- mod. 28 ----------

    private val c5h80 = TaskerCondition("claude", "claude:five_hour", "Sessione 5 ore", 80)

    @Test fun condizioneSoddisfattaONo() {
        assertEquals(true, conditionSatisfied(c5h80, listOf(session("claude", 85.0, reset15)), now))
        assertEquals(true, conditionSatisfied(c5h80, listOf(session("claude", 80.0, reset15)), now))
        assertEquals(false, conditionSatisfied(c5h80, listOf(session("claude", 79.0, reset15)), now))
        assertNull(conditionSatisfied(c5h80, listOf(weekly("claude", 95.0)), now))     // finestra assente
        assertNull(conditionSatisfied(c5h80, emptyList(), now))
        // reset già passato: il consumo è ripartito, la condizione non vale più
        assertEquals(false, conditionSatisfied(c5h80, listOf(session("claude", 95.0, now.minusSeconds(60))), now))
    }

    @Test fun condizioneSullaPiuCriticaDelServizio() {
        val any = TaskerCondition("claude", TaskerCondition.ANY, "", 80)
        val ws = listOf(session("claude", 30.0, reset15), weekly("claude", 85.0), session("codex", 99.0, reset15, "codex:primary"))
        assertEquals(true, conditionSatisfied(any, ws, now))
        assertEquals(false, conditionSatisfied(any, listOf(session("claude", 30.0, reset15), weekly("claude", 50.0)), now))
        assertNull(conditionSatisfied(any, listOf(session("codex", 99.0, reset15, "codex:primary")), now))
    }

    @Test fun descrizioneDellaCondizione() {
        assertEquals("Claude 5 ore oltre 80%", conditionBlurb(c5h80))
        assertEquals("Claude settimana oltre 80%", conditionBlurb(TaskerCondition("claude", "claude:seven_day", "Settimana", 80)))
        assertEquals("Claude (la più critica) oltre 80%", conditionBlurb(TaskerCondition("claude", TaskerCondition.ANY, "", 80)))
    }

    @Test fun valoriNonFidatiDelBundle() {
        assertNull(conditionFromValues("xyz", "xyz:a", "A", 80))
        assertNull(conditionFromValues(null, "*", "", 80))
        assertNull(conditionFromValues("claude", "claude:five_hour", "Sessione 5 ore", 0))
        assertNull(conditionFromValues("claude", "claude:five_hour", "Sessione 5 ore", 101))
        assertNull(conditionFromValues("claude", "codex:primary", "Sessione 5 ore", 80))   // chiave di un altro servizio
        assertNull(conditionFromValues("claude", "claude:" + "x".repeat(200), "Lunga", 80))
        assertEquals(c5h80, conditionFromValues("claude", "claude:five_hour", "Sessione 5 ore", 80))
        assertEquals(TaskerCondition("claude", "*", "", 100), conditionFromValues("claude", null, "ignorata", 100))
        assertEquals(TaskerCondition("codex", "*", "", 1), conditionFromValues("codex", "*", "x", 1))
    }

    @Test fun extraDelBroadcast() {
        val w = session("claude", 82.6, reset15)
        val e = taskerExtras(w, now).toMap()
        assertEquals(listOf("service", "service_name", "window", "window_label", "percent", "resets_at", "resets_in_min"),
            taskerExtras(w, now).map { it.first })
        assertEquals("claude", e["service"])
        assertEquals("Claude", e["service_name"])
        assertEquals("claude:five_hour", e["window"])
        assertEquals("Sessione 5 ore", e["window_label"])
        assertEquals("82", e["percent"])
        assertEquals("2026-11-30T15:00:00Z", e["resets_at"])
        assertEquals("65", e["resets_in_min"])
        val none = taskerExtras(UsageWindow("codex", "codex:primary", "Sessione 5 ore", 120.4, null, five), now).toMap()
        assertEquals("120", none["percent"])
        assertEquals("", none["resets_at"])
        assertEquals("", none["resets_in_min"])
        val past = taskerExtras(session("claude", 10.0, now.minusSeconds(5)), now).toMap()
        assertEquals("0", past["resets_in_min"])
        assertFalse(e.values.any { it.contains("sessionKey", ignoreCase = true) })
    }
}
