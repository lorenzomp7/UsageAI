package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant

/**
 * Logica pura del mini-grafico (mod. 61) nelle righe dell'app e del widget a elenco: l'andamento del periodo
 * attuale dallo storico di 30 giorni (StoricoLogic.kt). Niente Android: si prova con JUnit (ContiSuperficiTest).
 * Le coordinate del disegno usano chartXY, come il grafico grande dello Storico.
 */

/** Punti da disegnare: (istante in secondi, %) del periodo attuale, in ordine di tempo. Meno di 3 → vuota. */
fun sparkSeries(points: List<Punto>, w: UsageWindow, now: Instant): List<Pair<Long, Double>> {
    val mine: List<Pair<Long, Double>> = periodoPunti(points, w, now).sortedBy { it.t }.map { Pair(it.t, it.u) }
    return if (mine.size < 3) emptyList() else mine
}

/**
 * Inizio e fine dell'asse orizzontale, in secondi: da (reset − durata) ad adesso se reset e durata sono noti,
 * altrimenti dal primo all'ultimo punto (con i punti vuoti: adesso … adesso).
 */
fun sparkRange(series: List<Pair<Long, Double>>, w: UsageWindow, now: Instant): Pair<Long, Long> {
    val reset: Instant? = w.resetsAt
    val len: Duration? = w.length
    if (reset != null && len != null && !len.isZero && !len.isNegative) {
        val start: Long = reset.minus(len).epochSecond
        return Pair(start, maxOf(start, now.epochSecond))
    }
    if (series.isEmpty()) return Pair(now.epochSecond, now.epochSecond)
    return Pair(series.minOf { it.first }, series.maxOf { it.first })
}

/** Testo per i lettori di schermo: «Andamento del periodo: da 12% a 63%» (dal primo all'ultimo punto). */
fun sparkDescription(series: List<Pair<Long, Double>>): String {
    if (series.isEmpty()) return "Andamento del periodo: nessun dato"
    return "Andamento del periodo: da ${roundPct(series.first().second)}% a ${roundPct(series.last().second)}%"
}
