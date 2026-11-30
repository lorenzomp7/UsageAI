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
        assertTrue(a.text, a.text.startsWith("Il limite si è azzerato (utilizzo: 2%, prima 95%)."))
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

    @Test fun scenarioAAccountChangeBeforeReset() {
        // cambio account prima del reset: 95% -> 10% con un'altra ora di reset, nessun avviso
        val r = step(emptyMap(), session(95.0, now.plus(h(3))), now)
        val r2 = step(r.second, session(10.0, now.plus(h(5))), now.plus(m(5)))
        assertTrue(r2.first.isEmpty())
    }

    @Test fun scenarioACredentialChangeForgetsLastUtil() {
        val r = step(emptyMap(), session(95.0, now.plus(h(1))), now)
        val withOther = r.second + ("codex:week" to WindowState(lastUtil = 50.0))
        val state = forgetLastUtil(withOther, "claude")
        assertNull(state["claude:five_hour"]?.lastUtil)
        assertEquals(50.0, state["codex:week"]?.lastUtil)
        // anche dopo l'ora del vecchio reset il nuovo account non dà un avviso
        val r2 = step(state, session(10.0, now.plus(h(6))), now.plus(h(1)).plus(m(5)))
        assertTrue(r2.first.isEmpty())
    }

    @Test fun sameAccountLoginAgainNoRepeatedAlerts() {
        // nuovo accesso con lo stesso account: soglie, ritmo e quota di oggi già avvisati non tornano
        val s = AlertSettings(resetEnabled = true)   // tutti gli avvisi accesi (default)
        val ws = listOf(session(95.0, now.plus(h(1))), week(90.0, now.plus(Duration.ofDays(1))))
        val r = evaluate(ws, s, emptyMap(), now, ZoneOffset.UTC)
        assertTrue(r.first.isNotEmpty())
        val r2 = evaluate(ws, s, forgetLastUtil(r.second, "claude"), now.plus(m(5)), ZoneOffset.UTC)
        assertTrue(r2.first.map { it.title }.toString(), r2.first.isEmpty())
        assertEquals(95.0, r2.second["claude:five_hour"]?.lastUtil)
    }

    @Test fun faultyDropBeforeResetKeepsLastUtil() {
        val reset = now.plus(h(1))
        var r = step(emptyMap(), session(95.0, reset), now)
        r = step(r.second, session(0.0, reset), now.plus(m(20)))
        assertTrue(r.first.isEmpty())
        assertEquals(95.0, r.second["claude:five_hour"]?.lastUtil)
        assertEquals(reset.plus(m(1)), nextResetAlarmAt(listOf(session(0.0, reset)), now.plus(m(20)), r.second))
        assertNull(nextResetAlarmAt(listOf(session(0.0, reset)), now.plus(m(20))))
        r = step(r.second, session(0.0, reset), reset.plus(m(2)))
        assertEquals(listOf("claude:five_hour:reset"), r.first.map { it.key })
    }

    @Test fun smallDropBeforeResetUpdatesLastUtil() {
        val reset = now.plus(h(1))
        var r = step(emptyMap(), session(95.0, reset), now)
        r = step(r.second, session(80.0, reset), now.plus(m(20)))
        assertEquals(80.0, r.second["claude:five_hour"]?.lastUtil)
    }

    @Test fun scenarioGFaultyZeroThenRealReset() {
        val oldReset = now.plus(h(2))
        var r = step(emptyMap(), session(95.0, oldReset), now)
        r = step(r.second, session(0.0, now.plus(h(7))), now.plus(m(15)))
        assertTrue(r.first.isEmpty())
        r = step(r.second, session(95.0, oldReset), now.plus(m(30)))
        assertTrue(r.first.isEmpty())
        r = step(r.second, session(1.0, oldReset.plus(h(5))), oldReset.plus(m(2)))
        assertEquals(listOf("claude:five_hour:reset"), r.first.map { it.key })
        r = step(r.second, session(3.0, oldReset.plus(h(5))), oldReset.plus(m(20)))
        assertTrue(r.first.isEmpty())
    }

    @Test fun sameWindowZeroedAfterResetTime() {
        val reset = now.plus(h(1))
        var r = step(emptyMap(), session(95.0, reset), now)
        // prima dell'ora di reset un calo nella stessa finestra non conta
        r = step(r.second, session(40.0, reset), now.plus(m(30)))
        assertTrue(r.first.isEmpty())
        r = step(emptyMap(), session(95.0, reset), now)
        r = step(r.second, session(3.0, reset), reset.plus(m(1)))
        assertEquals(listOf("claude:five_hour:reset"), r.first.map { it.key })
        // poi arriva la nuova ora di reset: nessun secondo avviso
        r = step(r.second, session(4.0, reset.plus(h(5))), reset.plus(m(16)))
        assertTrue(r.first.isEmpty())
    }

    @Test fun noAlertLongAfterReset() {
        val reset = now.plus(h(1))
        val r = step(emptyMap(), session(95.0, reset), now)
        assertTrue(step(r.second, session(2.0, reset.plus(h(15))), reset.plus(h(13))).first.isEmpty())
        assertEquals(1, step(r.second, session(2.0, reset.plus(h(15))), reset.plus(h(11))).first.size)
    }

    @Test fun claudeNullResetAndZeroAfterReset() {
        val reset = now.plus(h(1))
        var r = step(emptyMap(), session(95.0, reset), now)
        r = step(r.second, session(0.0, null), reset.plus(m(3)))
        assertEquals(1, r.first.size)
        assertEquals("Il limite si è azzerato (utilizzo: 0%, prima 95%).", r.first[0].text)
        r = step(r.second, session(0.0, null), reset.plus(m(18)))
        assertTrue(r.first.isEmpty())
    }

    @Test fun oldStateWithoutResetAlerted() {
        val reset = now.plus(h(1))
        val json = """{"claude:five_hour":{"resets_at":"$reset","notified":[80],"pace_notified":false,""" +
            """"day":"2026-11-27","day_start":60.0,"day_notified":false,"last_util":95.0}}"""
        val state = stateFromJson(json)
        assertNull(state["claude:five_hour"]?.resetAlerted)
        val r = step(state, session(2.0, reset.plus(h(5))), reset.plus(m(2)))
        assertEquals(1, r.first.size)
    }

    @Test fun roundingHalfUp() {
        assertEquals(listOf(1, 2, 3, 95, 2), listOf(0.5, 1.5, 2.5, 94.5, 2.49).map { roundHalfUp(it) })
        val r = step(emptyMap(), session(94.5, now.plus(h(1))), now)
        val r2 = step(r.second, session(2.5, now.plus(h(6))), now.plus(h(1)).plus(m(5)))
        assertTrue(r2.first[0].text, r2.first[0].text.startsWith("Il limite si è azzerato (utilizzo: 3%, prima 95%)."))
    }

    @Test fun scheduleAlarmOnlyWhenEverythingIsOn() {
        val on = AlertSettings(resetEnabled = true)
        assertTrue(shouldScheduleResetAlarm(on, notificationsEnabled = true, backgroundEnabled = true))
        assertFalse(shouldScheduleResetAlarm(AlertSettings(), notificationsEnabled = true, backgroundEnabled = true))
        assertFalse(shouldScheduleResetAlarm(on, notificationsEnabled = false, backgroundEnabled = true))
        assertFalse(shouldScheduleResetAlarm(on, notificationsEnabled = true, backgroundEnabled = false))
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
