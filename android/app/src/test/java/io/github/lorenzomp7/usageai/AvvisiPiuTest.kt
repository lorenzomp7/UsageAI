package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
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
}
