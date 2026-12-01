package io.github.lorenzomp7.usageai

import java.time.Instant
import java.time.ZoneId

/*
 * Avvisi in più della quarta tornata (B2): riserva settimanale (mod. 43). Logica pura, senza Android;
 * AvvisiPiu.kt legge le impostazioni e la chiama dal controllo. È la stessa di windows/usageai/piu.py.
 */

// ---------- mod. 43: riserva settimanale ----------

/** Riserva tenuta da parte sui periodi lunghi (settimana e mese), una sola per tutti i servizi (D11). */
val RESERVE_OPTIONS: List<Int> = listOf(0, 10, 20, 30)

/** «dal 70%», «dall'80%»: la preposizione «da» con l'articolo. */
private fun pctDal(n: Int): String = "d" + pctAl(n)

/**
 * Riga sotto la barra (solo periodi lunghi, con la riserva accesa):
 * «Riserva 20%: libera fino all'80% (ora 63%)», oppure «Sei nella riserva: 84% (libera fino all'80%)».
 */
fun reserveLine(w: UsageWindow, reservePct: Int): String? {
    if (reservePct <= 0 || w.isInfo || !w.isLong) return null
    val free: Int = 100 - reservePct
    val now: Int = roundPct(w.utilization)
    return if (w.utilization >= free) "Sei nella riserva: $now% (libera fino ${pctAl(free)})"
    else "Riserva $reservePct%: libera fino ${pctAl(free)} (ora $now%)"
}

/** Reset nella chiave dell'avviso: secondi, 0 se manca. */
private fun resetKey(w: UsageWindow): Long = w.resetsAt?.epochSecond ?: 0L

/**
 * Avvisi della riserva e nuovo insieme delle chiavi già avvisate. Per ogni periodo lungo: «5% prima della riserva»
 * quando l'uso arriva a 100 − R − 5, «sei nella riserva» quando arriva a 100 − R; una volta per finestra (chiavi
 * «<finestra>:riserva5:<reset>» e «<finestra>:riserva:<reset>»). Chi salta tutte e due le soglie insieme riceve solo
 * «sei nella riserva». Le chiavi con il reset passato (o senza reset e senza più la finestra) escono dall'insieme.
 */
fun reserveAlerts(
    windows: List<UsageWindow>,
    reservePct: Int,
    notified: Set<String>,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
): Pair<List<Alert>, Set<String>> {
    val keys: Set<String> = windows.map { it.key }.toSet()
    val kept: MutableSet<String> = notified.filter { k ->
        val reset: Long = k.substringAfterLast(':').toLongOrNull() ?: return@filter false
        if (reset > 0L) reset > now.epochSecond else k.substringBefore(":riserva") in keys
    }.toMutableSet()
    if (reservePct !in 1..99) return emptyList<Alert>() to kept
    val free: Int = 100 - reservePct
    val alerts = mutableListOf<Alert>()
    for (w in windows) {
        if (w.isInfo || !w.isLong) continue
        val near = "${w.key}:riserva5:${resetKey(w)}"
        val inside = "${w.key}:riserva:${resetKey(w)}"
        val now100: Int = roundPct(w.utilization)
        val reset: String = formatReset(w.resetsAt, now, zone)
        if (w.utilization >= free) {
            if (inside !in kept) {
                alerts += Alert(inside, "${w.fullLabel}: sei nella riserva",
                    "Sei ${pctAl(now100)}: oltre questo punto usi il $reservePct% tenuto per le emergenze. $reset")
            }
            kept += inside
            kept += near
        } else if (w.utilization >= free - 5) {
            if (near !in kept) {
                alerts += Alert(near, "${w.fullLabel}: 5% prima della riserva",
                    "Sei ${pctAl(now100)}: la riserva del $reservePct% parte ${pctDal(free)}. $reset")
            }
            kept += near
        }
    }
    return alerts to kept
}
