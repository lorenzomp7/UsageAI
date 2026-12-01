package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * Prossimi reset raggruppati per giorno (mod. 49): logica pura, senza Android. Su Windows è
 * windows/usageai/prossimi_reset.py (sottomenu «Prossimi reset»).
 */

/** Una riga: l'ora del reset e il testo «15:00 · Claude · Sessione 5 ore (82%)». */
data class ResetRow(val at: Instant, val text: String)

/**
 * I reset dei prossimi [days] giorni, in ordine di ora e raggruppati per giorno locale: «Oggi», «Domani», poi
 * «mer 03/12». Solo finestre con la percentuale (non le righe informative) e con il reset nel futuro; al massimo
 * [max] righe. Vuoto se non ce ne sono (nessuna sezione).
 */
fun upcomingResets(
    windows: List<UsageWindow>,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
    days: Long = 7,
    max: Int = 20,
): List<Pair<String, List<ResetRow>>> {
    val limit: Instant = now.plus(Duration.ofDays(days))
    val rows: List<Pair<UsageWindow, Instant>> = windows
        .filter { !it.isInfo }
        .mapNotNull { w -> w.resetsAt?.takeIf { it.isAfter(now) && !it.isAfter(limit) }?.let { w to it } }
        .sortedBy { it.second }
        .take(max)
    val today: LocalDate = now.atZone(zone).toLocalDate()
    val groups = LinkedHashMap<String, MutableList<ResetRow>>()
    for ((w, at) in rows) {
        val t = at.atZone(zone)
        val d: LocalDate = t.toLocalDate()
        val group: String = when (d) {
            today -> "Oggi"
            today.plusDays(1) -> "Domani"
            else -> "%s %02d/%02d".format(DAYS_IT[d.dayOfWeek.value - 1], d.dayOfMonth, d.monthValue)
        }
        val text = "%02d:%02d · %s (%d%%)".format(t.hour, t.minute, w.fullLabel, roundPct(w.utilization))
        groups.getOrPut(group) { mutableListOf() } += ResetRow(at, text)
    }
    return groups.map { (k, v) -> k to v.toList() }
}
