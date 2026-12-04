package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * Mod. 34 (sesta tornata, D36): le soglie scattano anche sulla «Settimana Fable» di Claude, non solo il parser.
 * Stessi casi di windows/tests/test_revisione6_soglie.py.
 */
class SoglieFableTest {
    /** Reset della Fable nella fixture: 16/09/2026 20:00 UTC; quattro giorni prima, a metà settimana. */
    private val now: Instant = Instant.parse("2026-09-12T12:00:00Z")

    private fun fable(util: Double): UsageWindow {
        val path = "claude/usage.ClaudeUsageParserTest_kt.json"
        val json = listOf(File("../../fixtures/$path"), File("../fixtures/$path"), File("fixtures/$path")).first { it.exists() }.readText()
        val w = Parsers.claude(json, now).first { it.key == "claude:seven_day_fable" }
        assertTrue(w.isLong)
        assertEquals(Duration.ofDays(7), w.length)
        return w.copy(utilization = util)
    }

    @Test fun fableAt80GivesTwoAlertsThenNothing() {
        val (alerts, state) = evaluate(listOf(fable(80.0)), AlertSettings(), emptyMap(), now, ZoneOffset.UTC)
        assertEquals(listOf("claude:seven_day_fable", "claude:seven_day_fable:forecast"), alerts.map { it.key })
        assertTrue(alerts.all { it.key.startsWith("claude:seven_day_fable") && "Settimana Fable" in it.title })
        assertEquals("Claude · Settimana Fable: 80% (soglia 75%)", alerts[0].title)
        assertEquals(listOf(50, 75), state.getValue("claude:seven_day_fable").notified)
        // Secondo controllo, stessa finestra e stesso valore: nessun avviso nuovo.
        val (again, _) = evaluate(listOf(fable(80.0)), AlertSettings(), state, now.plus(Duration.ofMinutes(15)), ZoneOffset.UTC)
        assertEquals(emptyList<Alert>(), again)
    }

    @Test fun fableThreshold90OnTheNextCheck() {
        val (_, state) = evaluate(listOf(fable(80.0)), AlertSettings(), emptyMap(), now, ZoneOffset.UTC)
        val (alerts, _) = evaluate(listOf(fable(92.0)), AlertSettings(), state, now.plus(Duration.ofMinutes(15)), ZoneOffset.UTC)
        assertEquals(listOf("Claude · Settimana Fable: 92% (soglia 90%)"), alerts.filter { it.key == "claude:seven_day_fable" }.map { it.title })
    }

    @Test fun fableAt40GivesNoAlert() {
        val (alerts, _) = evaluate(listOf(fable(40.0)), AlertSettings(), emptyMap(), now, ZoneOffset.UTC)
        assertEquals(emptyList<Alert>(), alerts)
    }
}
