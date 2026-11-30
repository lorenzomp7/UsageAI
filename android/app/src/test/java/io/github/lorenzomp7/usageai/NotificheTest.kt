package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/** Gruppi per servizio e «Silenzia fino al reset» (mod. 26, solo Android): la parte pura. */
class NotificheTest {
    private val now: Instant = Instant.parse("2026-11-27T12:00:00Z")
    private val sessionReset: Instant = now.plus(Duration.ofHours(2))
    private val weekReset: Instant = now.plus(Duration.ofDays(3))

    private val session = UsageWindow("claude", "claude:five_hour", "Sessione 5 ore", 85.0, sessionReset, Duration.ofHours(5))
    private val week = UsageWindow("claude", "claude:seven_day", "Settimana", 80.0, weekReset, Duration.ofDays(7))
    private val windows = listOf(session, week)

    private fun alert(key: String) = Alert(key, "titolo $key", "testo")

    @Test fun threeClaudeAlertsShareOneGroup() {
        val keys = listOf("claude:seven_day", "claude:seven_day:pace", "claude:seven_day:day")
        assertEquals(setOf("usageai.claude"), keys.map { groupKeyOf(it) }.toSet())
        assertEquals("usageai.codex", groupKeyOf("codex:primary"))
        assertEquals("claude", providerOf("claude:five_hour:unused"))
    }

    @Test fun groupSummaryIsSilentOnlyIfAllChildrenAre() {
        assertEquals("unused", groupChannelOf(listOf("unused", "unused")))
        assertEquals("alerts", groupChannelOf(listOf("unused", "alerts")))
        assertEquals("alerts", groupChannelOf(emptyList()))
        // riassunto di fine silenzio: «unused» solo se tutte le voci sono di quota non usata
        assertEquals("unused", alertChannelOf("claude:seven_day:unused"))
        assertEquals("alerts", alertChannelOf("claude:seven_day:pace"))
        assertEquals("unused", groupChannelOf(listOf("claude:five_hour:unused", "codex:primary:unused").map { alertChannelOf(it) }))
        assertEquals("alerts", groupChannelOf(listOf("claude:five_hour:unused", "codex:primary").map { alertChannelOf(it) }))
    }

    @Test fun windowKeyIsTheLongestPrefix() {
        val keys = windows.map { it.key }
        assertEquals("claude:five_hour", windowKeyOf("claude:five_hour:pace", keys))
        assertEquals("claude:seven_day", windowKeyOf("claude:seven_day", keys))
        assertNull(windowKeyOf("codex:primary", keys))
        assertNull(windowKeyOf("claude:five_hours", keys))   // non è un prefisso seguito da «:»
        assertEquals("x:a:b", windowKeyOf("x:a:b:pace", listOf("x:a", "x:a:b")))
    }

    @Test fun muteHidesOnlyThatWindowUntilTheReset() {
        val muted = muteWindow(emptyMap(), "claude:five_hour", sessionReset.toString())
        val alerts = listOf(alert("claude:five_hour"), alert("claude:five_hour:unused"), alert("claude:seven_day:pace"))
        assertEquals(listOf("claude:seven_day:pace"), filterMuted(alerts, muted, windows).map { it.key })
        assertTrue(isMuted(muted, session))
        assertFalse(isMuted(muted, week))
        // reset spostato di oltre 30 minuti: è una finestra nuova, non più silenziata
        val moved = session.copy(resetsAt = sessionReset.plus(Duration.ofHours(5)))
        assertFalse(isMuted(muted, moved))
        assertEquals(3, filterMuted(alerts, muted, listOf(moved, week)).size)
        assertTrue(cleanMuted(muted, listOf(moved, week), now).isEmpty())
        // stesso reset: la voce resta; reset passato: la voce sparisce
        assertEquals(muted, cleanMuted(muted, windows, now))
        assertTrue(cleanMuted(muted, windows, sessionReset).isEmpty())
        // servizio assente (spento o in errore): la voce resta fino al reset
        assertEquals(muted, cleanMuted(muted, listOf(week), now))
        // spostamento piccolo (entro 30 minuti): stessa finestra
        assertTrue(isMuted(muted, session.copy(resetsAt = sessionReset.plus(Duration.ofMinutes(10)))))
    }

    @Test fun canMuteNeedsAResetAndIsNotOnTheResetAlert() {
        assertTrue(canMute("claude:five_hour", session))
        assertTrue(canMute("claude:five_hour:unused", session))
        assertFalse(canMute("claude:five_hour:reset", session))
        assertFalse(canMute("cursor:plan", UsageWindow("cursor", "cursor:plan", "Mese", 50.0, null, null)))
        assertFalse(canMute("claude:five_hour", null))
    }

    @Test fun queueAndMutedMapJson() {
        val muted = muteWindow(muteWindow(emptyMap(), "claude:five_hour", sessionReset.toString()), "codex:primary", weekReset.toString())
        assertEquals(muted, mapFromJson(mapToJson(muted)))
        val q = listOf(
            QueuedAlert("claude:seven_day", "Claude · Settimana: 80% (soglia 75%)", "reset …", 1L),
            QueuedAlert("codex:primary:pace", "Veloce", "", now.toEpochMilli()),
        )
        assertEquals(q, queueFromJson(queueToJson(q)))
    }
}
