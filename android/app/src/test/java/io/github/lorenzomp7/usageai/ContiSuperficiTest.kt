package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/**
 * Quarta tornata, branch riquadro-widget (solo logica pura): scorciatoie (mod. 27), barra a segmenti (mod. 64),
 * mini-grafico (mod. 61) e più account (mod. 20 e 60).
 */
class ContiSuperficiTest {
    private val now: Instant = Instant.parse("2026-12-01T12:00:00Z")

    private fun win(provider: String, key: String, util: Double, label: String = "Settimana", note: String? = null) =
        UsageWindow(provider, "$provider:$key", label, util, null, null, note = note)

    // ---------- mod. 27: scorciatoie ----------

    @Test fun shortcutProvidersTakesTheThreeMostCritical() {
        val ws = listOf(
            win("claude", "five_hour", 40.0),
            win("claude", "seven_day", 95.0),
            win("codex", "primary", 70.0),
            win("gemini", "daily", 10.0),
            win("cursor", "month", 85.0),
            win("copilot", "premium", 20.0),
            // riga informativa al 100: non conta
            win("perplexity", "credits", 100.0, note = "3 crediti"),
        )
        assertEquals(listOf("claude", "cursor", "codex"), shortcutProviders(ws, now))
        assertEquals(listOf("claude", "cursor"), shortcutProviders(ws, now, max = 2))
        assertEquals(emptyList<String>(), shortcutProviders(ws, now, max = 0))
        assertEquals(emptyList<String>(), shortcutProviders(emptyList(), now))
        // Senza doppioni: due finestre di Claude in cima danno un solo Claude.
        assertEquals(listOf("claude", "codex"), shortcutProviders(listOf(ws[1], ws[0], ws[2]), now))
    }
}
