package io.github.lorenzomp7.usageai

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Giorni di uso a settimana (mod. 3). Logica pura.
 *
 * Con 7 giorni il tempo è quello vero; con 6, 5 o 4 contano solo lun-sab, lun-ven o lun-gio.
 * I confini dei giorni sono a mezzanotte locale (ora legale compresa).
 * Come windows/usageai/workdays.py.
 */

/** Etichette per l'impostazione «Giorni di uso a settimana». */
val WORK_DAY_OPTIONS: List<Pair<Int, String>> =
    listOf(7 to "Tutti i giorni (7)", 6 to "Lun-sab (6)", 5 to "Lun-ven (5)", 4 to "Lun-gio (4)")

/** Vero se [day] è un giorno di uso: tutti con 7, altrimenti da lunedì fino al giorno numero [workDays]. */
fun isWorkDay(day: DayOfWeek, workDays: Int): Boolean = workDays >= 7 || day.value <= workDays

/** Millisecondi di uso fra [from] e [to]: 0 se [to] non viene dopo [from]; con 7 giorni i millisecondi veri. */
fun workMillis(from: Instant, to: Instant, workDays: Int, zone: ZoneId): Long {
    if (!to.isAfter(from)) return 0L
    if (workDays >= 7) return to.toEpochMilli() - from.toEpochMilli()
    var total = 0L
    var day: LocalDate = from.atZone(zone).toLocalDate()
    val last: LocalDate = to.atZone(zone).toLocalDate()
    while (!day.isAfter(last)) {
        if (isWorkDay(day.dayOfWeek, workDays)) {
            val start: Instant = day.atStartOfDay(zone).toInstant()
            val end: Instant = day.plusDays(1).atStartOfDay(zone).toInstant()
            val a: Long = maxOf(start.toEpochMilli(), from.toEpochMilli())
            val b: Long = minOf(end.toEpochMilli(), to.toEpochMilli())
            if (b > a) total += b - a
        }
        day = day.plusDays(1)
    }
    return total
}

/**
 * L'istante che viene [workMs] millisecondi di uso dopo [from], saltando i giorni non attivi.
 * Si ferma dopo 400 giorni di calendario (e restituisce dove è arrivato).
 */
fun plusWorkMillis(from: Instant, workMs: Long, workDays: Int, zone: ZoneId): Instant {
    if (workDays >= 7 || workMs <= 0L) return from.plusMillis(maxOf(workMs, 0L))
    var left: Long = workMs
    var cursor: Instant = from
    var day: LocalDate = from.atZone(zone).toLocalDate()
    repeat(400) {
        val end: Instant = day.plusDays(1).atStartOfDay(zone).toInstant()
        if (isWorkDay(day.dayOfWeek, workDays)) {
            val available: Long = end.toEpochMilli() - cursor.toEpochMilli()
            if (left <= available) return cursor.plusMillis(left)
            left -= available
        }
        cursor = end
        day = day.plusDays(1)
    }
    return cursor
}
