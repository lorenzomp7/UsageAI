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

/**
 * Mod. 22 (riquadro nelle Impostazioni rapide) e 23 (widget ad anello): logica pura di SurfaceLogic.kt.
 * Dati scelti in modo che l'ordine per % e quello per criticità (Critical.kt, branch previsione) coincidano.
 */
class RiquadroWidgetTest {
    private val now: Instant = Instant.parse("2026-09-09T12:00:00Z")   // mercoledì
    private val utc: ZoneId = ZoneOffset.UTC

    // claude: settimana al 90% a 3 giorni su 7 → finisce prima del reset
    private val claudeWeek = UsageWindow(
        "claude", "claude:seven_day", "Settimana", 90.0, now.plus(Duration.ofDays(4)), Duration.ofDays(7),
    )
    // codex: settimana al 20% a 3 giorni su 7 → arriva al reset
    private val codexWeek = UsageWindow(
        "codex", "codex:secondary", "Settimana", 20.0, now.plus(Duration.ofDays(4)), Duration.ofDays(7),
    )
    // codex: sessione breve al 10%, a 3 ore su 5
    private val codexSession = UsageWindow(
        "codex", "codex:primary", "Sessione 5 ore", 10.0, now.plus(Duration.ofHours(2)), Duration.ofHours(5),
    )
    private val all = listOf(codexSession, codexWeek, claudeWeek)

    // ---------- riquadro (mod. 22) ----------

    @Test fun tileSubtitleShowsMostCritical() {
        assertEquals("Claude 90%", tileSubtitle(all, emptyMap(), now))
        assertEquals("Nessun dato", tileSubtitle(emptyList(), emptyMap(), now))
        assertEquals("Errore", tileSubtitle(emptyList(), mapOf("claude" to "Accesso scaduto"), now))
    }

    @Test fun tileSubtitleIgnoresInfoRows() {
        val info = UsageWindow("claude", "claude:resets", "Reset disponibili", 0.0, null, null, note = "3")
        assertEquals("Nessun dato", tileSubtitle(listOf(info), emptyMap(), now))
    }

    @Test fun overThresholdUsesLowestThresholdOfEachKind() {
        assertTrue(overThreshold(all, AlertSettings()))
        assertFalse(overThreshold(all, AlertSettings(longEnabled = false)))
        assertFalse(overThreshold(listOf(codexWeek, codexSession), AlertSettings()))
        // sessione breve all'80%: conta la soglia breve, solo se accesa
        val hot = codexSession.copy(utilization = 80.0)
        assertTrue(overThreshold(listOf(hot), AlertSettings()))
        assertFalse(overThreshold(listOf(hot), AlertSettings(shortEnabled = false)))
        assertFalse(overThreshold(emptyList(), AlertSettings()))
    }

    // ---------- widget ad anello (mod. 23) ----------

    @Test fun ringPickByKeyOrMostCritical() {
        assertEquals(codexWeek, ringPick("codex", "", all, now))
        assertEquals(codexSession, ringPick("codex", "codex:primary", all, now))
        assertEquals(codexWeek, ringPick("codex", "codex:sparita", all, now))
        assertEquals(claudeWeek, ringPick("claude", "", all, now))
        assertNull(ringPick("gemini", "", all, now))
        // la chiave di un altro servizio non vale
        assertEquals(codexWeek, ringPick("codex", "claude:seven_day", all, now))
    }

    @Test fun ringTitleWithWarning() {
        assertEquals("Claude · Settimana", ringTitle("claude", claudeWeek, emptyMap()))
        assertEquals("⚠ Claude · Settimana", ringTitle("claude", claudeWeek, mapOf("claude" to "Errore")))
        assertEquals("Gemini", ringTitle("gemini", null, emptyMap()))
    }

    @Test fun ringSubFallsBackToReset() {
        assertEquals("reset dom 12:00", ringSub(codexWeek, now, utc))
    }

    @Test fun compactResetFormats() {
        assertEquals("nessun reset", compactReset(null, now, utc))
        assertEquals("reset in corso", compactReset(now.minusSeconds(60), now, utc))
        assertEquals("reset in corso", compactReset(now, now, utc))
        assertEquals("reset tra 3 h 20 min", compactReset(now.plus(Duration.ofMinutes(200)), now, utc))
        assertEquals("reset tra 45 min", compactReset(now.plus(Duration.ofMinutes(45)), now, utc))
        assertEquals("reset ven 09:00", compactReset(Instant.parse("2026-09-11T09:00:00Z"), now, utc))
        assertEquals("reset gio 12:00", compactReset(now.plus(Duration.ofHours(24)), now, utc))
        assertEquals("reset 29/09 12:00", compactReset(Instant.parse("2026-09-29T12:00:00Z"), now, utc))
    }

    @Test fun ringColorBoundaries() {
        assertEquals(0xFF2EA043.toInt(), ringColor(59.9))
        assertEquals(0xFFE68C14.toInt(), ringColor(60.0))
        assertEquals(0xFFE68C14.toInt(), ringColor(84.9))
        assertEquals(0xFFD2322D.toInt(), ringColor(85.0))
        assertEquals(0xFFD2322D.toInt(), ringColor(120.0))
    }

    @Test fun ringSweepIsClamped() {
        assertEquals(0f, ringSweep(0.0), 0.001f)
        assertEquals(0f, ringSweep(-5.0), 0.001f)
        assertEquals(215.64f, ringSweep(59.9), 0.01f)
        assertEquals(216f, ringSweep(60.0), 0.001f)
        assertEquals(306f, ringSweep(85.0), 0.001f)
        assertEquals(360f, ringSweep(120.0), 0.001f)
    }
}
