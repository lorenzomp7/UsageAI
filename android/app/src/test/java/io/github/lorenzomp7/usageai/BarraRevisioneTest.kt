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
 * Correzioni della revisione dei mod. 25, 39 e 28: scadenza e ripubblicazione delle icone, limite alle risposte
 * della condizione di Tasker, riga del registro per gli errori delle superfici. Logica pura di BarraLogic.kt.
 */
class BarraRevisioneTest {
    private val now: Instant = Instant.parse("2026-11-30T13:55:00Z")
    private val nowMs: Long = now.toEpochMilli()
    private val min: Long = 60_000L

    private fun session(util: Double, reset: Instant?) =
        UsageWindow("claude", "claude:five_hour", "Sessione 5 ore", util, reset, Duration.ofHours(5))

    // ---------- scadenza delle icone ----------

    @Test fun tettoDiDueIntervalli() {
        assertEquals(30 * min, PIN_MAX_AGE_MS)
        assertEquals(2 * CHECK_INTERVAL_MS, PIN_MAX_AGE_MS)
    }

    @Test fun scadenzaAlResetSeVicino() {
        assertEquals(10 * min, pinTimeoutMs(session(50.0, now.plusSeconds(600)), now))
    }

    @Test fun scadenzaColTettoSeResetLontanoAssenteOPassato() {
        assertEquals(PIN_MAX_AGE_MS, pinTimeoutMs(session(50.0, now.plus(Duration.ofHours(3))), now))
        assertEquals(PIN_MAX_AGE_MS, pinTimeoutMs(session(50.0, null), now))
        assertEquals(PIN_MAX_AGE_MS, pinTimeoutMs(session(50.0, now.minusSeconds(60)), now))
        assertEquals(PIN_MAX_AGE_MS, pinTimeoutMs(session(50.0, now), now))
    }

    @Test fun tettoPersonalizzato() {
        assertEquals(5 * min, pinTimeoutMs(session(50.0, null), now, capMs = 5 * min))
        assertEquals(3 * min, pinTimeoutMs(session(50.0, now.plusSeconds(180)), now, capMs = 5 * min))
    }

    // ---------- ripubblicazione delle icone ----------

    private val key = pinKey("72", "Claude 72%", "Sessione 5 ore · tra 2h")

    @Test fun primaVoltaONonAttivaSiPubblica() {
        assertTrue(pinNeedsRepost(null, key, nowMs, active = true))
        assertTrue(pinNeedsRepost(PinShown(key, nowMs), key, nowMs, active = false))
    }

    @Test fun stessoContenutoEStessaScadenzaNonSiRipubblica() {
        val prev = PinShown(key, nowMs + 10 * min)
        assertFalse(pinNeedsRepost(prev, key, nowMs + 10 * min, active = true))
        // arrotondamento al millisecondo
        assertFalse(pinNeedsRepost(prev, key, nowMs + 10 * min - 1, active = true))
        assertFalse(pinNeedsRepost(prev, key, nowMs + 10 * min + 1, active = true))
    }

    @Test fun contenutoCambiatoSiRipubblica() {
        val prev = PinShown(key, nowMs + 10 * min)
        assertTrue(pinNeedsRepost(prev, pinKey("73", "Claude 73%", "Sessione 5 ore · tra 2h"), nowMs + 10 * min, true))
        assertTrue(pinNeedsRepost(prev, pinKey("72", "Claude 72%", "Sessione 5 ore · tra 1h"), nowMs + 10 * min, true))
        // i separatori non confondono i campi
        assertTrue(pinKey("7", "2a", "b") != pinKey("72", "a", "b"))
    }

    @Test fun scadenzaAllungataOltreIlMargineSiRipubblica() {
        val prev = PinShown(key, nowMs + PIN_MAX_AGE_MS)
        // «Aggiorna ora» 2 minuti dopo: la scadenza si allunga di 2 minuti, dentro il margine
        assertFalse(pinNeedsRepost(prev, key, nowMs + 2 * min + PIN_MAX_AGE_MS, true))
        assertFalse(pinNeedsRepost(prev, key, nowMs + PIN_REPOST_SLACK_MS + PIN_MAX_AGE_MS, true))
        // controllo periodico 15 minuti dopo: va allungata, altrimenti scadrebbe prima del controllo successivo
        assertTrue(pinNeedsRepost(prev, key, nowMs + CHECK_INTERVAL_MS + PIN_MAX_AGE_MS, true))
    }

    @Test fun scadenzaAnticipataSiRipubblica() {
        val prev = PinShown(key, nowMs + PIN_MAX_AGE_MS)
        assertTrue(pinNeedsRepost(prev, key, nowMs + 5 * min, true))
    }

    @Test fun conControlliOgniQuartoDOraLIconaNonScadeMai() {
        // Simulazione: controlli ogni 15 minuti con «Aggiorna ora» in mezzo, dati uguali e reset lontano.
        var prev: PinShown? = null
        val steps = listOf(0L, 3, 15, 16, 30, 45, 47, 60, 75, 90)
        for (m in steps) {
            val t = nowMs + m * min
            val deadline = t + PIN_MAX_AGE_MS
            if (prev != null) assertTrue("scaduta al minuto $m", prev.deadlineMs > t)
            if (pinNeedsRepost(prev, key, deadline, active = true)) prev = PinShown(key, deadline)
            assertTrue("almeno 25 minuti dopo il controllo del minuto $m", prev!!.deadlineMs - t >= PIN_MAX_AGE_MS - PIN_REPOST_SLACK_MS)
        }
    }

    // ---------- limite alle risposte di Tasker ----------

    private fun cond(service: String = "claude", threshold: Int = 80, window: String = TaskerCondition.ANY) =
        TaskerCondition(service, window, "", threshold)

    @Test fun stessaCondizioneEntroUnSecondoUsaLaRispostaGiaData() {
        val l = TaskerQueryLimiter()
        var calls = 0
        assertEquals(16, l.answer(cond(), 1000) { calls++; 16 })
        assertEquals(16, l.answer(cond(), 1500) { calls++; 17 })
        assertEquals(16, l.answer(cond(), 1999) { calls++; 17 })
        assertEquals(1, calls)
        // dopo un secondo si rivaluta
        assertEquals(17, l.answer(cond(), 2000) { calls++; 17 })
        assertEquals(2, calls)
    }

    @Test fun condizioniDiverseDelloStessoServizioSiValutanoTutte() {
        val l = TaskerQueryLimiter()
        assertEquals(16, l.answer(cond(threshold = 80), 1000) { 16 })
        assertEquals(17, l.answer(cond(threshold = 95), 1001) { 17 })
        assertEquals(16, l.answer(cond(window = "claude:seven_day"), 1002) { 16 })
    }

    @Test fun oltreIlLimitePerServizioSconosciuta() {
        val l = TaskerQueryLimiter(perService = 3)
        for (t in 1..3) assertEquals(17, l.answer(cond(threshold = t), 1000L + t) { 17 })
        assertNull(l.answer(cond(threshold = 4), 1010) { 17 })
        // altro servizio: limite a parte
        assertEquals(16, l.answer(cond(service = "codex", threshold = 4), 1010) { 16 })
        // le condizioni già valutate restano servite dalla risposta in memoria
        assertEquals(17, l.answer(cond(threshold = 1), 1500) { 18 })
        // il secondo dopo si ricomincia
        assertEquals(18, l.answer(cond(threshold = 4), 2001) { 18 })
    }

    @Test fun orologioCheTornaIndietroNonBlocca() {
        val l = TaskerQueryLimiter(perService = 1)
        assertEquals(16, l.answer(cond(), 5000) { 16 })
        assertEquals(17, l.answer(cond(), 1000) { 17 })
    }

    @Test fun memoriaLimitata() {
        val l = TaskerQueryLimiter(perService = 1000, maxKeys = 4)
        for (t in 1..50) l.answer(cond(threshold = t), 1000) { 17 }
        // nessuna eccezione e le ultime restano in memoria
        assertEquals(17, l.answer(cond(threshold = 50), 1001) { 99 })
    }

    // ---------- registro diagnostico ----------

    @Test fun rigaDelRegistroSoloSuperficieEClasse() {
        val line = surfaceErrorLine(now, "notifica fissa", "SecurityException", ZoneOffset.UTC)
        assertEquals("2026-11-30 13:55:00 · usageai · errore interno · HTTP – · notifica fissa · SecurityException", line)
    }

    @Test fun classeRipulita() {
        val line = surfaceErrorLine(now, "Tasker e Automate", "Strana\nclasse mario@example.com · x", ZoneOffset.UTC)
        assertTrue(line.endsWith(" · Tasker e Automate · Stranaclassemarioexample.comx"))
        assertFalse('\n' in line)
        assertTrue(surfaceErrorLine(now, "icone", null, ZoneOffset.UTC).endsWith(" · icone · Errore"))
        assertTrue(surfaceErrorLine(now, "icone", "", ZoneOffset.UTC).endsWith(" · icone · Errore"))
        assertEquals(100, surfaceErrorLine(now, "x", "A".repeat(500), ZoneOffset.UTC).substringAfterLast(" · ").length)
    }

    @Test fun righeUgualiSiSommanoNelRegistro() {
        val a = surfaceErrorLine(now, "notifica fissa", "SecurityException", ZoneOffset.UTC)
        val b = surfaceErrorLine(now.plusSeconds(900), "notifica fissa", "SecurityException", ZoneOffset.UTC)
        val lines = appendDiag(appendDiag(emptyList(), a), b)
        assertEquals(1, lines.size)
        assertTrue(lines[0].endsWith("(×2)"))
    }
}
