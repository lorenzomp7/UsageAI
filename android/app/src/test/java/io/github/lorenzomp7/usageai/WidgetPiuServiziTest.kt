package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Mod. 63, 62 e 24: widget «il più critico», widget con più servizi ed elenco (solo logica pura).
 * Le finestre non hanno durata: così l'ordine dipende solo dalla percentuale e i test valgono sia con il
 * Critical.kt di oggi sia con quello del branch previsione (che usa anche la previsione).
 */
class WidgetPiuServiziTest {
    private val now: Instant = Instant.parse("2026-09-09T12:00:00Z")   // mercoledì
    private val utc: ZoneId = ZoneOffset.UTC

    private fun win(provider: String, key: String, util: Double, resetsAt: Instant? = null, label: String = "Settimana") =
        UsageWindow(provider, "$provider:$key", label, util, resetsAt, null)

    // ---------- mod. 63: 2×2 «il più critico» ----------

    @Test fun ringPickAnyFollowsTheMostCritical() {
        val claude = win("claude", "seven_day", 70.0)
        val codex = win("codex", "secondary", 60.0)
        assertEquals(claude, ringPickAny(listOf(codex, claude), now))
        // Codex supera Claude: il widget cambia servizio da solo.
        val codexUp = codex.copy(utilization = 80.0)
        assertEquals(codexUp, ringPickAny(listOf(codexUp, claude), now))
        assertNull(ringPickAny(emptyList(), now))
        // Le righe solo informative non contano.
        val info = UsageWindow("claude", "claude:resets", "Reset disponibili", 99.0, null, null, note = "3")
        assertNull(ringPickAny(listOf(info), now))
    }

    @Test fun ringSubAnyTexts() {
        // Senza motivo: il servizio e il reset compatto.
        val claude = win("claude", "five_hour", 40.0, now.plus(Duration.ofMinutes(200)), "Sessione 5 ore")
        assertEquals("Claude\nreset tra 3h20", ringSubAny(claude, now, utc))
        assertEquals("ChatGPT/Codex\nnessun reset", ringSubAny(win("codex", "secondary", 10.0), now, utc))
        // Con un motivo: servizio · motivo, e sotto quando arriva il reset.
        val full = win("claude", "seven_day", 100.0, Instant.parse("2026-09-11T09:00:00Z"))
        assertEquals("Claude · esaurita\nven 09:00", ringSubAny(full, now, utc))
        // Motivo senza reset: una riga sola.
        assertEquals("Claude · esaurita", ringSubAny(win("claude", "seven_day", 100.0), now, utc))
    }
}
