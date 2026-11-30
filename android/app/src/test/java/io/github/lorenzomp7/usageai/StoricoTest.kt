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

/** Storico di 30 giorni (mod. 21): gli stessi casi di windows/tests/test_storico_costi.py. */
class StoricoTest {
    private val now: Instant = Instant.parse("2026-11-20T12:00:00Z")   // venerdì
    private val week = Duration.ofDays(7)

    private fun win(reset: Instant?, length: Duration? = week, workDays: Int = 7, u: Double = 10.0) =
        UsageWindow("claude", "claude:seven_day", "Settimana", u, reset, length, workDays = workDays)

    /** Simula i controlli: salva come Storico.registra (riga scritta e riletta, poi shouldStore). */
    private fun registra(file: MutableList<String>, p: Punto) {
        val line = storicoLine(p)
        val q = parseStoricoLine(line)!!
        val last = file.mapNotNull { parseStoricoLine(it) }.lastOrNull { it.key == q.key }
        if (shouldStore(last, q)) file += line
    }

    @Test fun dueGiorniOgni15MinutiTornanoTutteLeMisureSalvate() {
        val reset = now.plus(Duration.ofDays(3))
        val file = mutableListOf<String>()
        val t0 = now.minus(Duration.ofDays(2)).epochSecond
        for (i in 0 until 2 * 96) {
            // sale di 0,04 ogni 15 minuti: non tutte le misure passano shouldStore
            registra(file, Punto(t0 + i * 900L, "claude:seven_day", 20.0 + i * 0.04, reset.epochSecond))
        }
        val saved = file.mapNotNull { parseStoricoLine(it) }
        assertTrue(saved.size in 2 until 2 * 96)
        assertEquals(saved, periodoPunti(saved, win(reset), now))
    }

    @Test fun dopoIlResetIlPeriodoNuovoParteVuoto() {
        val reset = now.minus(Duration.ofMinutes(30))   // il reset è appena passato
        val file = mutableListOf<String>()
        for (i in 0 until 10) registra(file, Punto(now.epochSecond - 3600L * (11 - i), "claude:seven_day", 50.0 + i, reset.epochSecond))
        val nuovo = reset.plus(week)
        assertEquals(10, periodoPunti(file.mapNotNull { parseStoricoLine(it) }, win(reset), now).size)
        assertTrue(periodoPunti(file.mapNotNull { parseStoricoLine(it) }, win(nuovo), now).isEmpty())
        registra(file, Punto(now.epochSecond, "claude:seven_day", 0.0, nuovo.epochSecond))
        assertEquals(1, periodoPunti(file.mapNotNull { parseStoricoLine(it) }, win(nuovo), now).size)
    }

    @Test fun senzaResetGliUltimi30Giorni() {
        val pts = listOf(
            Punto(now.epochSecond - 31L * 86_400, "perplexity:credits", 1.0, null),
            Punto(now.epochSecond - 29L * 86_400, "perplexity:credits", 2.0, null),
            Punto(now.epochSecond - 60, "perplexity:credits", 3.0, null),
            Punto(now.epochSecond - 60, "altro", 3.0, null),
        )
        val w = UsageWindow("perplexity", "perplexity:credits", "Crediti", 3.0, null, null)
        assertEquals(listOf(2.0, 3.0), periodoPunti(pts, w, now).map { it.u })
    }

    @Test fun shouldStoreRegole() {
        val last = Punto(1_000_000L, "k", 50.0, 2_000_000L)
        assertTrue(shouldStore(null, last))
        assertFalse(shouldStore(last, last.copy(t = last.t + 600, u = 50.05)))
        assertTrue(shouldStore(last, last.copy(t = last.t + 600, u = 50.1)))
        assertTrue(shouldStore(Punto(0, "k", 50.2, null), Punto(600, "k", 50.3, null)))   // 0,1 in virgola mobile
        assertTrue(shouldStore(last, last.copy(t = last.t + 61 * 60)))
        assertFalse(shouldStore(last, last.copy(t = last.t + 59 * 60)))
        assertTrue(shouldStore(last, last.copy(t = last.t + 600, reset = last.reset!! + 7 * 86_400L)))
        assertFalse(shouldStore(last, last.copy(t = last.t + 600, reset = last.reset!! + 600)))   // entro 30 min
        assertTrue(shouldStore(last, last.copy(t = last.t + 600, reset = null)))
    }

    @Test fun potaturaSottoIlLimiteESenzaRigheVecchie() {
        val lines = mutableListOf<String>()
        val t0 = now.epochSecond - 31L * 86_400   // un giorno in più dei 30 da tenere
        for (step in 0 until 31 * 96) for (k in 0 until 10) {
            lines += storicoLine(Punto(t0 + step * 900L, "claude:finestra_numero_$k", (step * 7 + k) % 1000 / 10.0, now.epochSecond + 86_400))
        }
        assertTrue(lines.sumOf { it.length + 1 } > STORICO_MAX_BYTES)
        val kept = pruneStorico(lines, now)
        assertTrue(kept.sumOf { it.toByteArray().size + 1 } <= STORICO_KEEP_BYTES)
        assertTrue(kept.isNotEmpty())
        assertTrue(kept.all { parseStoricoLine(it)!!.t >= now.epochSecond - STORICO_DAYS * 86_400L })
        assertEquals(lines.last(), kept.last())   // si tengono le più nuove
        // senza limite di byte restano solo i 30 giorni
        val days = pruneStorico(lines, now, Int.MAX_VALUE)
        assertEquals(lines.count { parseStoricoLine(it)!!.t >= now.epochSecond - 30L * 86_400 }, days.size)
    }

    @Test fun diagonaleDelRitmoCostante() {
        val reset = now.plus(Duration.ofDays(2))
        val c = idealCurve(win(reset), now, zone = ZoneOffset.UTC)
        assertEquals(49, c.size)
        assertEquals(reset.minus(week).epochSecond, c.first().first)
        assertEquals(0.0, c.first().second, 1e-9)
        assertEquals(reset.epochSecond, c.last().first)
        assertEquals(100.0, c.last().second, 1e-9)
        assertTrue(idealCurve(win(reset, length = null), now).isEmpty())
        assertTrue(idealCurve(win(null), now).isEmpty())
    }

    @Test fun conLunVenPiattaNelFineSettimana() {
        val rome = ZoneId.of("Europe/Rome")
        val reset = Instant.parse("2026-11-23T08:00:00Z")   // lunedì 9:00 a Roma
        val c = idealCurve(win(reset, workDays = 5), now, zone = rome)
        val sat = Instant.parse("2026-11-20T23:00:00Z").epochSecond   // sabato 00:00 a Roma
        val mon = Instant.parse("2026-11-22T23:00:00Z").epochSecond   // lunedì 00:00 a Roma
        val weekend = c.filter { it.first in sat..mon }
        assertTrue(weekend.size >= 3)
        assertTrue(weekend.all { kotlin.math.abs(it.second - weekend.first().second) < 1e-9 })
        assertEquals(0.0, c.first().second, 1e-9)
        assertEquals(100.0, c.last().second, 1e-9)
        assertTrue(c.zipWithNext().all { (a, b) -> b.second >= a.second - 1e-9 && b.first > a.first })
    }

    @Test fun coordinateDelGrafico() {
        assertEquals(Pair(10f, 90f), chartXY(0, 0.0, 0, 100, 200f, 100f, 10f))
        assertEquals(Pair(190f, 10f), chartXY(100, 100.0, 0, 100, 200f, 100f, 10f))
        assertEquals(Pair(100f, 50f), chartXY(50, 50.0, 0, 100, 200f, 100f, 10f))
        assertEquals(Pair(190f, 10f), chartXY(100, 120.0, 0, 100, 200f, 100f, 10f))   // 120% limitato
        assertEquals(Pair(10f, 90f), chartXY(-5, -3.0, 0, 100, 200f, 100f, 10f))
    }

    @Test fun righeRovinateSiSaltano() {
        assertEquals("100;a_b_c;12.3;", storicoLine(Punto(100, "a;b\nc", 12.34, null)))
        assertEquals(Punto(100, "k", 12.3, 200), parseStoricoLine("100;k;12.3;200"))
        assertEquals(Punto(100, "k", 12.3, null), parseStoricoLine("100;k;12.3;"))
        assertNull(parseStoricoLine("100;a;b;12.3;"))   // «;» nella chiave
        assertNull(parseStoricoLine("100;k;12.3"))
        assertNull(parseStoricoLine("x;k;12.3;"))
        assertNull(parseStoricoLine("100;;12.3;"))
        assertNull(parseStoricoLine("100;k;NaN;"))
        assertNull(parseStoricoLine("100;k;1.0;abc"))
        assertNull(parseStoricoLine(""))
        val kept = pruneStorico(listOf("rotta", "${now.epochSecond};k;1.0;", "1;2;3"), now)
        assertEquals(listOf("${now.epochSecond};k;1.0;"), kept)
    }
}
