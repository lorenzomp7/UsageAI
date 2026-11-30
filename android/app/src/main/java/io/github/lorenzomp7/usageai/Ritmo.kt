package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * Riga «Ritmo» dei periodi lunghi (mod. 2): riserva o deficit sul ritmo costante e budget per i giorni
 * che restano, «puoi usare l'8,6% al giorno fino al reset». Il budget è un testo, non un avviso.
 * Logica pura. Come windows/usageai/ritmo.py.
 */

/** Percentuale con un decimale e l'articolo: «il 14,3%», «l'8,6%», «l'11,2%», «lo 0,5%», «l'80,0%». */
fun pctArticolo1(v: Double): String {
    val s: String = fmtPct(v)
    val whole: Int = s.substringBefore(',').toIntOrNull() ?: return "il $s%"
    return when {
        whole == 0 && !s.startsWith("-") -> "lo $s%"
        whole > 0 && readsWithVowel(whole) -> "l'$s%"
        else -> "il $s%"
    }
}

/**
 * «puoi usare il 14,3% al giorno fino al reset»: quello che resta diviso i giorni (di uso) che restano.
 * Con meno di un giorno: «puoi usare il 40,0% fino al reset». Null se è esaurita, per le sessioni o senza reset.
 */
fun budgetText(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String? {
    if (w.isInfo || !w.isLong) return null
    val reset: Instant = w.resetsAt ?: return null
    if (!reset.isAfter(now) || w.utilization >= 100.0) return null
    val left: Double = 100.0 - w.utilization
    val leftMs: Long = if (w.workDays < 7) workMillis(now, reset, w.workDays, zone)
    else Duration.between(now, reset).toMillis()
    val days: Double = leftMs / 86_400_000.0
    if (days < 1.0) return "puoi usare ${pctArticolo1(left)} fino al reset"
    val suffix: String = if (w.workDays < 7) "al giorno di uso" else "al giorno"
    return "puoi usare ${pctArticolo1(left / days)} $suffix fino al reset"
}

/** «in deficit di 20% (ideale 50%) · puoi usare l'8,6% al giorno fino al reset» (il budget solo se c'è). */
fun paceLine(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String? {
    val pace: String = paceText(w, now, zone) ?: return null
    val budget: String? = budgetText(w, now, zone)
    return if (budget != null) "$pace · $budget" else pace
}
