package io.github.lorenzomp7.usageai

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs

/*
 * Avvisi in più della quarta tornata (B2): riserva settimanale (mod. 43), molto spazio nella sessione (mod. 58),
 * riepilogo del lunedì (mod. 44), intervallo della previsione (mod. 55). Logica pura, senza Android;
 * AvvisiPiu.kt legge le impostazioni e la chiama dal controllo. È la stessa di windows/usageai/piu.py.
 */

// ---------- mod. 43: riserva settimanale ----------

/** Riserva tenuta da parte sui periodi lunghi (settimana e mese), una sola per tutti i servizi (D11). */
val RESERVE_OPTIONS: List<Int> = listOf(0, 10, 20, 30)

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
        val resetS: Long = w.resetsAt?.epochSecond ?: 0L   // reset nella chiave: secondi, 0 se manca
        val near = "${w.key}:riserva5:$resetS"
        val inside = "${w.key}:riserva:$resetS"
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
                    // «dal 70%», «dall'80%»: «d» + «al 70%», «all'80%»
                    "Sei ${pctAl(now100)}: la riserva del $reservePct% parte d${pctAl(free)}. $reset")
            }
            kept += near
        }
    }
    return alerts to kept
}

// ---------- mod. 58: molto spazio nella sessione ----------

/** Sotto questa % a metà sessione c'è «molto spazio» (come SessionSense). */
const val ROOMY_MAX_PCT = 15.0

/**
 * Avvisi «molto spazio» e nuovo insieme delle chiavi già avvisate. Solo sessioni brevi con durata e reset: passata
 * metà della durata e uso sotto [ROOMY_MAX_PCT], una volta per sessione (chiave «<finestra>:<reset>:spazio», che va
 * sul canale senza suono «info»). Mai nelle ore di silenzio, e senza coda: semplicemente non parte. Le chiavi con il
 * reset passato escono dall'insieme.
 */
fun roomyAlerts(
    windows: List<UsageWindow>,
    notified: Set<String>,
    now: Instant,
    quiet: QuietHours,
    zone: ZoneId = ZoneId.systemDefault(),
): Pair<List<Alert>, Set<String>> {
    val kept: MutableSet<String> = notified.filter { k ->
        val reset: Long = k.removeSuffix(":spazio").substringAfterLast(':').toLongOrNull() ?: return@filter false
        k.endsWith(":spazio") && reset > now.epochSecond
    }.toMutableSet()
    if (isQuiet(now, quiet, zone)) return emptyList<Alert>() to kept
    val alerts = mutableListOf<Alert>()
    for (w in windows) {
        if (w.isInfo || w.isLong) continue
        val reset: Instant = w.resetsAt ?: continue
        val len: Duration = w.length ?: continue
        if (len.isZero || len.isNegative || !reset.isAfter(now)) continue
        val half: Instant = reset.minus(len).plus(len.dividedBy(2))
        if (now.isBefore(half) || w.utilization >= ROOMY_MAX_PCT) continue
        val key = "${w.key}:${reset.epochSecond}:spazio"
        if (key in kept) continue
        alerts += Alert(key, "${w.fullLabel}: molto spazio",
            "Solo ${pctArticolo(roundPct(w.utilization))} usato e mancano ${inText(reset, now).removePrefix("tra ")} al reset.")
        kept += key
    }
    return alerts to kept
}

// ---------- mod. 44: riepilogo del lunedì ----------

/**
 * La settimana del riepilogo («2026-W49») se è lunedì fra le 8:00 e le 9:59 (ora locale), fuori dalle ore di silenzio
 * e il riepilogo di questa settimana non è già partito ([lastWeek]); altrimenti null.
 */
fun weeklySummaryDue(now: Instant, lastWeek: String?, quiet: QuietHours, zone: ZoneId = ZoneId.systemDefault()): String? {
    val t = now.atZone(zone)
    if (t.dayOfWeek != DayOfWeek.MONDAY || t.hour !in 8..9) return null
    if (isQuiet(now, quiet, zone)) return null
    val d: LocalDate = t.toLocalDate()   // settimana ISO (da lunedì) nell'ora locale: «2026-W49»
    val week: String = "%d-W%02d".format(d.get(IsoFields.WEEK_BASED_YEAR), d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))
    return if (week == lastWeek) null else week
}

/**
 * Riepilogo della settimana passata (da lunedì 00:00 a lunedì 00:00, ora locale): per ogni periodo lungo attuale con
 * misure dello storico in quella settimana, picco, ultimo valore e giorni in cui l'aumento ha superato la quota
 * giornaliera. Titolo «UsageAI: la tua settimana», una parte per finestra separata da «; ». Null senza dati.
 * La chiave «riepilogo:<settimana>:riepilogo» va sul canale senza suono «info».
 */
fun weeklySummary(points: List<Punto>, windows: List<UsageWindow>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Alert? {
    /** Stesso reset di due misure dello storico (tolleranza di 30 minuti, come lo storico). */
    fun sameResetS(a: Long?, b: Long?): Boolean = if (a == null || b == null) a == null && b == null else abs(a - b) <= 1800L
    /** «2026-W49»: settimana ISO (da lunedì) nell'ora locale, come in [weeklySummaryDue]. */
    fun isoWeek(at: Instant, z: ZoneId): String {
        val d: LocalDate = at.atZone(z).toLocalDate()
        return "%d-W%02d".format(d.get(IsoFields.WEEK_BASED_YEAR), d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))
    }
    val thisMonday: LocalDate = now.atZone(zone).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val from: Long = thisMonday.minusDays(7).atStartOfDay(zone).toEpochSecond()
    val to: Long = thisMonday.atStartOfDay(zone).toEpochSecond()
    val parts = mutableListOf<String>()
    for (w in windows) {
        if (w.isInfo || !w.isLong) continue
        val mine: List<Punto> = points.filter { it.key == w.key && it.t < to }.sortedBy { it.t }
        val week: List<Punto> = mine.filter { it.t >= from }
        if (week.isEmpty()) continue
        val peak: Int = roundPct(week.maxOf { it.u })
        val end: Int = roundPct(week.last().u)
        // aumento di ogni giorno: somma degli aumenti fra due misure consecutive con lo stesso reset, al giorno della più nuova
        val perDay = HashMap<LocalDate, Double>()
        for (i in 1 until mine.size) {
            val a: Punto = mine[i - 1]
            val b: Punto = mine[i]
            if (b.t < from || !sameResetS(a.reset, b.reset) || b.u < a.u) continue
            val day: LocalDate = Instant.ofEpochSecond(b.t).atZone(zone).toLocalDate()
            perDay[day] = (perDay[day] ?: 0.0) + (b.u - a.u)
        }
        val quota: Double? = dailyQuota(w, zone)
        val tail: String = if (quota == null) "" else {
            val over: Int = perDay.values.count { it > quota + 1e-9 }
            ", " + when (over) {
                0 -> "nessun giorno sopra la quota"
                1 -> "1 giorno sopra la quota"
                else -> "$over giorni sopra la quota"
            }
        }
        parts += "${w.fullLabel}: picco $peak%, fine $end%$tail"
    }
    if (parts.isEmpty()) return null
    return Alert("riepilogo:${isoWeek(now, zone)}:riepilogo", "UsageAI: la tua settimana", parts.joinToString("; "))
}

// ---------- mod. 55: intervallo della previsione ----------

/** Giorni con dati che servono per l'intervallo (D12). */
const val RANGE_MIN_DAYS = 14

/**
 * Un profilo di 24 aumenti orari per ogni giorno passato con dati (ultimi 30 giorni, oggi escluso): gli aumenti fra
 * due misure consecutive della finestra [key] (stesso reset, al massimo 2 ore di distanza, aumento ≥ 0) vanno nell'ora
 * locale della misura più nuova. Con i giorni di uso (mod. 3) contano solo i giorni di uso.
 */
fun hourlyProfiles(points: List<Punto>, key: String, now: Instant, zone: ZoneId = ZoneId.systemDefault(),
                   workDays: Int = 7): List<DoubleArray> {
    val maxGapS = 2L * 3600L   // distanza massima fra due misure perché il loro aumento conti (2 ore)
    fun sameResetS(a: Long?, b: Long?): Boolean = if (a == null || b == null) a == null && b == null else abs(a - b) <= 1800L
    val today: LocalDate = now.atZone(zone).toLocalDate()
    val first: LocalDate = today.minusDays(STORICO_DAYS.toLong())
    val mine: List<Punto> = points.filter { it.key == key && it.t <= now.epochSecond }.sortedBy { it.t }
    val days = java.util.TreeMap<LocalDate, DoubleArray>()
    for (i in 1 until mine.size) {
        val a: Punto = mine[i - 1]
        val b: Punto = mine[i]
        if (b.t - a.t > maxGapS || !sameResetS(a.reset, b.reset) || b.u < a.u) continue
        val z = Instant.ofEpochSecond(b.t).atZone(zone)
        val day: LocalDate = z.toLocalDate()
        if (!day.isBefore(today) || day.isBefore(first) || !isWorkDay(day.dayOfWeek, workDays)) continue
        days.getOrPut(day) { DoubleArray(24) }[z.hour] += b.u - a.u
    }
    return days.values.toList()
}

/**
 * Intervallo probabile al reset (10° e 90° percentile, limitato a 0..999), o null. Solo periodi lunghi con reset e
 * durata e con almeno [RANGE_MIN_DAYS] giorni con dati. Ogni giorno con dati è uno scenario: dal momento attuale al
 * reset si sommano, ora per ora, gli aumenti di quel giorno nelle stesse ore (frazioni di ora comprese; con i giorni
 * di uso i giorni che non lo sono non aggiungono nulla). Valore = uso attuale + somma.
 */
fun forecastRange(points: List<Punto>, w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Pair<Double, Double>? {
    if (w.isInfo || !w.isLong) return null
    val reset: Instant = w.resetsAt ?: return null
    val len = w.length ?: return null
    if (len.isZero || len.isNegative || !reset.isAfter(now)) return null
    val profiles: List<DoubleArray> = hourlyProfiles(points, w.key, now, zone, w.workDays)
    if (profiles.size < RANGE_MIN_DAYS) return null
    // peso di ogni ora del giorno fra ora e il reset (ore intere e frazioni)
    val weights = DoubleArray(24)
    var t: Instant = now
    while (t.isBefore(reset)) {
        val z = t.atZone(zone)
        val next: Instant = z.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().let { if (it.isAfter(reset)) reset else it }
        if (isWorkDay(z.dayOfWeek, w.workDays)) weights[z.hour] += Duration.between(t, next).toMillis() / 3_600_000.0
        t = next
    }
    val values: List<Double> = profiles.map { p -> w.utilization + (0 until 24).sumOf { p[it] * weights[it] } }.sorted()
    /** Percentile [p] (0..1) con interpolazione lineare su [values], già in ordine. */
    fun percentile(p: Double): Double {
        if (values.size == 1) return values[0]
        val pos: Double = p * (values.size - 1)
        val lo: Int = pos.toInt()
        val hi: Int = minOf(lo + 1, values.size - 1)
        return values[lo] + (values[hi] - values[lo]) * (pos - lo)
    }
    return percentile(0.10).coerceIn(0.0, 999.0) to percentile(0.90).coerceIn(0.0, 999.0)
}

/** «Intervallo probabile al reset: tra il 70% e il 95%» (con gli articoli giusti: «tra il 70% e l'80%»). */
fun forecastRangeText(range: Pair<Double, Double>): String {
    val lo: Int = roundPct(range.first)
    val hi: Int = roundPct(range.second)
    return if (lo == hi) "Intervallo probabile al reset: circa ${pctArticolo(lo)}"
    else "Intervallo probabile al reset: tra ${pctArticolo(lo)} e ${pctArticolo(hi)}"
}
