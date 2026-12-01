package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
}
