package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** Avviso di reset avvenuto (mod. 4) e allarme all'ora del reset (mod. 57). Stessi casi di test_avvisi_reset.py. */
class AvvisiResetTest {
    private val now: Instant = Instant.parse("2026-11-27T12:00:00Z")

    /** Tutto spento tranne l'avviso di reset. */
    private fun onlyReset(enabled: Boolean = true) = AlertSettings(
        shortEnabled = false, thresholdsShort = emptyList(),
        longEnabled = false, thresholdsLong = emptyList(),
        paceEnabled = false, dailyEnabled = false, forecastEnabled = false,
        resetEnabled = enabled,
    )

    private fun session(util: Double, resetsAt: Instant?) =
        UsageWindow("claude", "claude:five_hour", "Sessione 5 ore", util, resetsAt, Duration.ofHours(5))

    private fun week(util: Double, resetsAt: Instant?) =
        UsageWindow("claude", "claude:seven_day", "Settimana", util, resetsAt, Duration.ofDays(7))

    private fun step(
        state: Map<String, WindowState>, w: UsageWindow, at: Instant, s: AlertSettings = onlyReset(),
    ): Pair<List<Alert>, Map<String, WindowState>> = evaluate(listOf(w), s, state, at, ZoneOffset.UTC)

    private fun h(n: Long): Duration = Duration.ofHours(n)
    private fun m(n: Long): Duration = Duration.ofMinutes(n)

    // ---------- mod. 4: avviso di reset ----------

    @Test fun resetAfter95PercentAlertsOnce() {
        var r = step(emptyMap(), session(95.0, now.plus(h(1))), now)
        assertTrue(r.first.isEmpty())
        val t1 = now.plus(h(1)).plus(m(5))
        r = step(r.second, session(2.0, now.plus(h(6))), t1)
        assertEquals(1, r.first.size)
        val a = r.first[0]
        assertEquals("claude:five_hour:reset", a.key)
        assertEquals("Claude · Sessione 5 ore: di nuovo disponibile", a.title)
        assertTrue(a.text, a.text.startsWith("Il limite si è azzerato: ora sei al 2% (prima 95%)."))
        assertTrue(a.text, a.text.contains("Prossimo reset"))
        // controllo successivo: nessun altro avviso
        r = step(r.second, session(5.0, now.plus(h(6))), t1.plus(m(15)))
        assertTrue(r.first.isEmpty())
    }

    @Test fun resetAlertSurvivesRestart() {
        fun reload(state: Map<String, WindowState>) = stateFromJson(stateToJson(state))
        var r = step(emptyMap(), session(95.0, now.plus(h(1))), now)
        val t1 = now.plus(h(1)).plus(m(5))
        r = step(reload(r.second), session(2.0, now.plus(h(6))), t1)
        assertEquals(1, r.first.size)
        val saved = reload(r.second)
        assertNotNull(saved["claude:five_hour"]?.resetAlerted)
        r = step(saved, session(2.0, now.plus(h(6))), t1.plus(m(15)))
        assertTrue(r.first.isEmpty())
        r = step(reload(r.second), session(5.0, now.plus(h(6))), t1.plus(m(30)))
        assertTrue(r.first.isEmpty())
    }

    @Test fun staleDataJumpingBackDoesNotAlertTwice() {
        val oldReset = now.plus(h(1))
        val newReset = now.plus(h(6))
        var r = step(emptyMap(), session(95.0, oldReset), now)
        val t = now.plus(h(1)).plus(m(5))
        r = step(r.second, session(2.0, newReset), t)
        assertEquals(1, r.first.size)
        // torna il dato vecchio (95% con il vecchio reset), poi di nuovo quello nuovo
        r = step(r.second, session(95.0, oldReset), t.plus(m(1)))
        assertTrue(r.first.isEmpty())
        r = step(r.second, session(2.0, newReset), t.plus(m(2)))
        assertTrue(r.first.isEmpty())
    }

    @Test fun noAlertFrom30Percent() {
        val r = step(emptyMap(), session(30.0, now.plus(h(1))), now)
        val r2 = step(r.second, session(0.0, now.plus(h(6))), now.plus(h(1)).plus(m(5)))
        assertTrue(r2.first.isEmpty())
    }

    @Test fun noAlertWhenSwitchedOff() {
        val off = onlyReset(enabled = false)
        val r = step(emptyMap(), session(95.0, now.plus(h(1))), now, off)
        val r2 = step(r.second, session(2.0, now.plus(h(6))), now.plus(h(1)).plus(m(5)), off)
        assertTrue(r2.first.isEmpty())
    }

    @Test fun noAlertWithoutARealDrop() {
        // nuova finestra ma il consumo è sceso solo di 20 punti: non è un reset confermato
        val r = step(emptyMap(), session(95.0, now.plus(h(1))), now)
        val r2 = step(r.second, session(75.0, now.plus(h(6))), now.plus(h(1)).plus(m(5)))
        assertTrue(r2.first.isEmpty())
    }

    @Test fun resetAlertIsOffByDefault() {
        assertFalse(AlertSettings().resetEnabled)
    }

    // ---------- mod. 57: ora dell'allarme ----------

    @Test fun alarmAtNearestAlmostFullWindow() {
        val ws = listOf(session(85.0, now.plus(h(3))), week(50.0, now.plus(Duration.ofDays(2))))
        assertEquals(now.plus(h(3)).plus(m(1)), nextResetAlarmAt(ws, now))
    }

    @Test fun noAlarmBelow80() {
        assertNull(nextResetAlarmAt(listOf(session(30.0, now.plus(h(3)))), now))
    }

    @Test fun alarmRetriesJustAfterReset() {
        assertEquals(now.plus(m(2)), nextResetAlarmAt(listOf(session(85.0, now.minus(m(5)))), now))
    }

    @Test fun alarmGivesUpAfter10Minutes() {
        assertNull(nextResetAlarmAt(listOf(session(85.0, now.minus(m(20)))), now))
    }

    @Test fun alarmIgnoresInfoRows() {
        val info = UsageWindow("codex", "codex:credits", "Crediti", 95.0, now.plus(h(1)), null, note = "12 crediti")
        assertNull(nextResetAlarmAt(listOf(info), now))
        assertEquals(now.plus(h(2)).plus(m(1)), nextResetAlarmAt(listOf(info, session(90.0, now.plus(h(2)))), now))
    }
}
