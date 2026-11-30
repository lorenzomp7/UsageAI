package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

/**
 * Storico di 30 giorni (mod. 21). Logica pura; la lettura e la scrittura del file sono in Storico.kt.
 * Come windows/usageai/storico.py.
 *
 * Il file ha una riga per misura: `<t_epoch_s>;<chiave>;<u con un decimale e il punto>;<reset_epoch_s o vuoto>`.
 * Una misura si salva se è la prima della sua chiave, se il valore è cambiato di almeno 0,1, se il reset è
 * cambiato o se è passata almeno 1 ora dall'ultima. Si tengono 30 giorni e al massimo circa 1 MB.
 */

const val STORICO_DAYS = 30
const val STORICO_MAX_BYTES = 1_000_000
const val STORICO_KEEP_BYTES = 900_000

/** Una misura: istante e reset in secondi, chiave della finestra, % usata. */
data class Punto(val t: Long, val key: String, val u: Double, val reset: Long?)

/** La riga del file. Nella chiave `;` e i ritorni a capo diventano `_`. */
fun storicoLine(p: Punto): String {
    val key: String = p.key.replace(';', '_').replace('\n', '_').replace('\r', '_')
    return "${p.t};$key;${String.format(Locale.US, "%.1f", p.u)};${p.reset ?: ""}"
}

/** Legge una riga; null se è rovinata (campi in più o in meno, numeri non validi, chiave vuota). */
fun parseStoricoLine(s: String): Punto? {
    val parts: List<String> = s.trimEnd('\r', '\n').split(';')
    if (parts.size != 4) return null
    val t: Long = parts[0].toLongOrNull() ?: return null
    val key: String = parts[1].takeIf { it.isNotEmpty() } ?: return null
    val u: Double = parts[2].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
    val reset: Long? = if (parts[3].isEmpty()) null else (parts[3].toLongOrNull() ?: return null)
    return Punto(t, key, u, reset)
}

/** Stesso reset, con la stessa tolleranza di 30 minuti di sameWindow (UsageLogic.kt). */
private fun stessoReset(a: Long?, b: Long?): Boolean =
    if (a == null || b == null) a == null && b == null else abs(a - b) <= 30L * 60L

/** Vero se [p] va salvata dopo [last] (l'ultima misura salvata della stessa chiave). */
fun shouldStore(last: Punto?, p: Punto): Boolean {
    if (last == null) return true
    if (abs(p.u - last.u) >= 0.1 - 1e-6) return true   // 1e-6: 50,3 − 50,2 in virgola mobile fa 0,0999…
    if (!stessoReset(last.reset, p.reset)) return true
    return p.t - last.t >= 3600L
}

/**
 * Potatura: toglie le righe rovinate e quelle di oltre 30 giorni, poi tiene le righe più nuove finché
 * stanno in [maxBytes] (a capo compreso). L'ordine resta quello del file.
 */
fun pruneStorico(lines: List<String>, now: Instant, maxBytes: Int = STORICO_KEEP_BYTES): List<String> {
    val limit: Long = now.epochSecond - STORICO_DAYS * 86_400L
    val valid: List<String> = lines.filter { l -> parseStoricoLine(l)?.let { it.t >= limit } == true }
    var bytes = 0L
    var from: Int = valid.size
    while (from > 0) {
        val size: Int = valid[from - 1].toByteArray(Charsets.UTF_8).size + 1
        if (bytes + size > maxBytes) break
        bytes += size
        from--
    }
    return valid.subList(from, valid.size).toList()
}

/**
 * Misure del periodo attuale di [w]: se reset e durata sono noti, quelle da (reset − durata) con lo stesso
 * reset (entro 30 minuti); altrimenti quelle degli ultimi 30 giorni. Mai quelle dopo [now].
 */
fun periodoPunti(points: List<Punto>, w: UsageWindow, now: Instant): List<Punto> {
    val nowS: Long = now.epochSecond
    val mine: List<Punto> = points.filter { it.key == w.key && it.t <= nowS }
    val reset: Instant? = w.resetsAt
    val len: Duration? = w.length
    if (reset == null || len == null || len.isZero || len.isNegative) {
        val limit: Long = nowS - STORICO_DAYS * 86_400L
        return mine.filter { it.t >= limit }
    }
    val start: Long = reset.minus(len).epochSecond
    return mine.filter { it.t >= start && stessoReset(it.reset, reset.epochSecond) }
}

/**
 * Diagonale del ritmo costante: (istante in secondi, % attesa) dall'inizio del periodo al reset, con
 * [steps] tratti uguali. Con meno di 7 giorni di uso ci sono anche le mezzanotti, così il fine settimana
 * resta piatto. Vuota senza reset o durata. La curva non dipende da [now] (tenuto come in Python).
 */
fun idealCurve(w: UsageWindow, now: Instant, steps: Int = 48, zone: ZoneId = ZoneId.systemDefault()): List<Pair<Long, Double>> {
    val reset: Instant = w.resetsAt ?: return emptyList()
    val len: Duration = w.length ?: return emptyList()
    if (len.isZero || len.isNegative || steps < 1) return emptyList()
    val start: Instant = reset.minus(len)
    val times = sortedSetOf<Long>()
    for (i in 0..steps) times += start.toEpochMilli() + len.toMillis() * i / steps
    if (w.isLong && w.workDays < 7) {
        var day: LocalDate = start.atZone(zone).toLocalDate().plusDays(1)
        while (true) {
            val m: Long = day.atStartOfDay(zone).toInstant().toEpochMilli()
            if (m >= reset.toEpochMilli()) break
            times += m
            day = day.plusDays(1)
        }
    }
    return times.mapNotNull { ms ->
        expectedUtilization(w, Instant.ofEpochMilli(ms), zone)?.let { Pair(Math.floorDiv(ms, 1000L), it) }
    }
}

/** Coordinate nel grafico: tempo fra [start] e [end] in orizzontale, % (limitata a 0..100) in verticale. */
fun chartXY(t: Long, u: Double, start: Long, end: Long, width: Float, height: Float, pad: Float): Pair<Float, Float> {
    val fx: Double = if (end > start) ((t - start).toDouble() / (end - start)).coerceIn(0.0, 1.0) else 0.0
    val fu: Double = (if (u.isFinite()) u else 0.0).coerceIn(0.0, 100.0) / 100.0
    val x: Float = pad + (fx * (width - 2 * pad)).toFloat()
    val y: Float = height - pad - (fu * (height - 2 * pad)).toFloat()
    return Pair(x, y)
}
