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
    private val rome: ZoneId = ZoneId.of("Europe/Rome")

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
    // riga solo informativa, con una percentuale alta che non deve contare
    private val claudeInfo = UsageWindow(
        "claude", "claude:resets", "Reset disponibili", 99.0, null, null, note = "3",
    )
    private val all = listOf(codexSession, codexWeek, claudeWeek)

    // ---------- percentuale ----------

    @Test fun pctLabelFloorsBelowHundred() {
        assertEquals("99%", pctLabel(99.6))
        assertEquals("99%", pctLabel(99.99))
        assertEquals("100%", pctLabel(100.0))
        assertEquals("120%", pctLabel(120.4))
        assertEquals("0%", pctLabel(0.4))
        assertEquals("0%", pctLabel(-3.0))
        assertEquals("72%", pctLabel(72.0))
    }

    // ---------- riquadro (mod. 22) ----------

    @Test fun tileSubtitleShowsMostCritical() {
        assertEquals("90% · Claude", tileSubtitle(all, emptyMap(), now))
        assertEquals("Nessun dato", tileSubtitle(emptyList(), emptyMap(), now))
        assertEquals("Errore", tileSubtitle(emptyList(), mapOf("claude" to "Accesso scaduto"), now))
        assertEquals("99% · Claude", tileSubtitle(listOf(claudeWeek.copy(utilization = 99.6)), emptyMap(), now))
    }

    @Test fun tileSubtitleIgnoresInfoRows() {
        assertEquals("Nessun dato", tileSubtitle(listOf(claudeInfo), emptyMap(), now))
        assertEquals("20% · ChatGPT/Codex", tileSubtitle(listOf(claudeInfo, codexWeek), emptyMap(), now))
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

    @Test fun overThresholdIgnoresInfoRows() {
        assertFalse(overThreshold(listOf(claudeInfo), AlertSettings()))
        assertFalse(overThreshold(listOf(claudeInfo, codexWeek), AlertSettings()))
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

    @Test fun ringPickSkipsInfoRowKey() {
        val ws = all + claudeInfo
        assertEquals(claudeWeek, ringPick("claude", "claude:resets", ws, now))
        assertEquals(claudeWeek, ringPick("claude", "", ws, now))
        assertNull(ringPick("claude", "claude:resets", listOf(claudeInfo), now))
    }

    @Test fun ringServiceWithWarning() {
        assertEquals("Claude", ringService("claude", emptyMap()))
        assertEquals("⚠ Claude", ringService("claude", mapOf("claude" to "Errore")))
        assertEquals("ignoto", ringService("ignoto", emptyMap()))
    }

    @Test fun ringSubAlwaysShowsReset() {
        assertEquals("reset dom 12:00", ringSub(codexWeek, now, utc))
        val exhausted = codexSession.copy(utilization = 100.0)
        assertEquals("esaurita · tra 2 h", ringSub(exhausted, now, utc))
        val exhaustedFar = codexWeek.copy(utilization = 100.0)
        assertEquals("esaurita · dom 12:00", ringSub(exhaustedFar, now, utc))
        assertEquals("esaurita", ringSub(exhausted.copy(resetsAt = null), now, utc))
        assertEquals("esaurita · in corso", ringSub(exhausted.copy(resetsAt = now.minusSeconds(5)), now, utc))
    }

    @Test fun shortReasonDropsVerb() {
        assertEquals("prima del reset", shortReason("finisce prima del reset"))
        assertEquals("esaurita", shortReason("esaurita"))
    }

    @Test fun compactResetFormats() {
        assertEquals("nessun reset", compactReset(null, now, utc))
        assertEquals("reset in corso", compactReset(now.minusSeconds(60), now, utc))
        assertEquals("reset in corso", compactReset(now, now, utc))
        assertEquals("reset tra 3 h 20 min", compactReset(now.plus(Duration.ofMinutes(200)), now, utc))
        assertEquals("reset tra 3 h", compactReset(now.plus(Duration.ofHours(3)), now, utc))
        assertEquals("reset tra 45 min", compactReset(now.plus(Duration.ofMinutes(45)), now, utc))
        assertEquals("reset ven 09:00", compactReset(Instant.parse("2026-09-11T09:00:00Z"), now, utc))
        assertEquals("reset gio 12:00", compactReset(now.plus(Duration.ofHours(24)), now, utc))
        assertEquals("reset 29/09 12:00", compactReset(Instant.parse("2026-09-29T12:00:00Z"), now, utc))
    }

    @Test fun compactResetRoundsMinutesUp() {
        assertEquals("reset tra 1 min", compactReset(now.plusSeconds(1), now, utc))
        assertEquals("reset tra 1 min", compactReset(now.plusSeconds(30), now, utc))
        assertEquals("reset tra 1 min", compactReset(now.plusSeconds(60), now, utc))
        assertEquals("reset tra 2 min", compactReset(now.plusSeconds(61), now, utc))
        // 2 h 59 min 30 s → 3 h, non «2 h 59 min» né «3 h 0 min»
        assertEquals("reset tra 3 h", compactReset(now.plusSeconds(3 * 3600 - 30), now, utc))
        // 23 h 59 min 30 s arrotondate a 24 h: si passa al giorno e all'ora
        assertEquals("reset gio 11:59", compactReset(now.plusSeconds(24 * 3600 - 30), now, utc))
    }

    @Test fun compactResetBoundaryAt144Hours() {
        val atBoundary = now.plus(Duration.ofHours(144))
        assertEquals("reset mar 11:59", compactReset(atBoundary.minusSeconds(60), now, utc))
        assertEquals("reset 15/09 12:00", compactReset(atBoundary, now, utc))
    }

    @Test fun compactResetAcrossDaylightSavingChangeInRome() {
        // 25/10/2026 alle 03:00 l'Italia torna all'ora solare (da +2 a +1)
        val beforeChange = Instant.parse("2026-10-23T12:00:00Z")
        assertEquals("reset sab 22:00", compactReset(Instant.parse("2026-10-24T20:00:00Z"), beforeChange, rome))
        val saturdayNoon = Instant.parse("2026-10-24T12:00:00Z")
        // la durata non cambia con l'ora legale: 19 h vere
        assertEquals("reset tra 19 h", compactReset(Instant.parse("2026-10-25T07:00:00Z"), saturdayNoon, rome))
        assertEquals("reset lun 08:00", compactReset(Instant.parse("2026-10-26T07:00:00Z"), saturdayNoon, rome))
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
