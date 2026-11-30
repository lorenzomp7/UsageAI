package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.time.ZoneId

/**
 * Storico breve di ogni finestra (mod. 54) e finestre «arricchite» con ritmo recente e giorni di uso (mod. 3).
 * Logica pura. Come windows/usageai/history.py.
 *
 * - Si tengono le ultime 26 ore (periodi lunghi) o l'ultima ora (sessioni), più l'ultimo campione più vecchio:
 *   così, dopo un buco (PC o telefono spento la notte o nel fine settimana), il ritmo copre anche il buco.
 *   Al massimo 400 campioni.
 * - L'ultimo campione è sempre la lettura più recente; quelli prima restano ad almeno 10 minuti l'uno dall'altro.
 * - Ritmo recente: dall'ultimo campione di almeno 24 h fa (sessioni: 30 min fa) all'ultima lettura; se non c'è,
 *   dal campione più vecchio. In ogni caso servono almeno 20 h di tempo vero (sessioni: 20 min).
 * - Con meno di 7 giorni di uso contano solo gli aumenti nei giorni di uso, divisi per il tempo di uso
 *   (almeno 20 h di uso: dopo il fine settimana il lunedì non basta da solo).
 */

/** Un campione: istante in millisecondi e % usata. */
data class Sample(val t: Long, val u: Double)

/** Aggiunge la lettura [util] di [now] e toglie i campioni troppo vecchi. Non cambia [samples]. */
fun addSample(samples: List<Sample>, now: Instant, util: Double, isLong: Boolean): List<Sample> {
    val keepMs: Long = if (isLong) 26L * 3_600_000L else 3_600_000L
    val minGapMs: Long = 10L * 60_000L
    val t: Long = now.toEpochMilli()
    val valid: List<Sample> = samples.filter { it.t <= t }
    val older: Sample? = valid.lastOrNull { it.t < t - keepMs }   // l'ultimo prima del limite resta
    val out: MutableList<Sample> = (listOfNotNull(older) + valid.filter { it.t >= t - keepMs }).toMutableList()
    if (!util.isFinite()) return out
    // L'ultimo campione a meno di 10 minuti dal penultimo era provvisorio: lo sostituisce quello nuovo.
    if (out.size >= 2 && out[out.size - 1].t - out[out.size - 2].t < minGapMs) out.removeAt(out.size - 1)
    out.add(Sample(t, util))
    return if (out.size > 400) out.subList(out.size - 400, out.size).toList() else out
}

/**
 * Ritmo recente: (punti all'ora, millisecondi veri coperti), oppure null se i dati non bastano.
 * Con [workDays] < 7 (periodi lunghi) i punti all'ora sono per ora di uso.
 */
private fun recentRate(samples: List<Sample>, now: Instant, isLong: Boolean, workDays: Int, zone: ZoneId): Pair<Double, Long>? {
    val last: Sample = samples.lastOrNull() ?: return null
    val backMs: Long = if (isLong) 24L * 3_600_000L else 30L * 60_000L
    val minTrueMs: Long = if (isLong) 20L * 3_600_000L else 20L * 60_000L
    val limit: Long = now.toEpochMilli() - backMs
    var i: Int = samples.indexOfLast { it.t <= limit && it.t < last.t }
    if (i < 0) i = 0   // nessun campione di 24 h (30 min) fa: dal più vecchio, se copre abbastanza tempo
    val ref: Sample = samples[i]
    val trueMs: Long = last.t - ref.t
    if (trueMs < minTrueMs) return null
    val wd: Int = if (isLong && workDays < 7) workDays else 7
    val rise: Double
    val spanMs: Long
    if (wd < 7) {
        // Solo gli aumenti nei giorni di uso: ogni tratto conta per la sua parte di tempo di uso.
        var r = 0.0
        for (k in i until samples.size - 1) {
            val a: Sample = samples[k]
            val b: Sample = samples[k + 1]
            val all: Long = b.t - a.t
            if (all <= 0L) continue
            val work: Long = workMillis(Instant.ofEpochMilli(a.t), Instant.ofEpochMilli(b.t), wd, zone)
            r += (b.u - a.u) * work.toDouble() / all.toDouble()
        }
        rise = r
        spanMs = workMillis(Instant.ofEpochMilli(ref.t), Instant.ofEpochMilli(last.t), wd, zone)
        if (spanMs < minTrueMs) return null
    } else {
        rise = last.u - ref.u
        spanMs = trueMs
    }
    val rate: Double = maxOf(0.0, rise) / (spanMs / 3_600_000.0)
    return if (rate.isFinite()) Pair(rate, trueMs) else null
}

/** Punti all'ora (di uso) del ritmo recente, oppure null se i dati non bastano. */
fun recentPerHour(
    samples: List<Sample>,
    now: Instant,
    isLong: Boolean,
    workDays: Int = 7,
    zone: ZoneId = ZoneId.systemDefault(),
): Double? = recentRate(samples, now, isLong, workDays, zone)?.first

/**
 * La finestra con il ritmo recente e i giorni di uso (solo per i periodi lunghi; le sessioni restano a 7).
 * Senza durata nota (es. crediti di Perplexity, Grok senza inizio periodo) niente ritmo recente (mod. 54).
 */
fun enrichWindow(
    w: UsageWindow,
    ws: WindowState?,
    workDays: Int,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
): UsageWindow {
    if (w.isInfo) return w
    val wd: Int = if (w.isLong && workDays in 4..6) workDays else 7
    val r: Pair<Double, Long>? = if (w.length == null) null else ws?.let { recentRate(it.samples, now, w.isLong, wd, zone) }
    return w.copy(recentPerHour = r?.first, recentHours = r?.let { it.second / 3_600_000.0 }, workDays = wd)
}

fun enrichWindows(
    windows: List<UsageWindow>,
    state: Map<String, WindowState>,
    workDays: Int,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
): List<UsageWindow> = windows.map { enrichWindow(it, state[it.key], workDays, now, zone) }

/** Campioni in JSON: [[t, u], ...]. */
fun samplesToJson(samples: List<Sample>): JsonArray = buildJsonArray {
    for (s in samples) add(buildJsonArray { add(JsonPrimitive(s.t)); add(JsonPrimitive(s.u)) })
}

/** Legge i campioni salvati: solo coppie [intero, numero finito], al massimo gli ultimi 400. */
fun samplesFromJson(e: JsonElement?): List<Sample> {
    val arr: JsonArray = e as? JsonArray ?: return emptyList()
    val out: List<Sample> = arr.mapNotNull { item ->
        val pair: JsonArray = item as? JsonArray ?: return@mapNotNull null
        if (pair.size != 2) return@mapNotNull null
        val p0: JsonPrimitive = pair[0] as? JsonPrimitive ?: return@mapNotNull null
        val p1: JsonPrimitive = pair[1] as? JsonPrimitive ?: return@mapNotNull null
        if (p0.isString || p1.isString) return@mapNotNull null
        val t: Long = p0.longOrNull ?: return@mapNotNull null
        val u: Double = p1.doubleOrNull ?: return@mapNotNull null
        if (u.isFinite()) Sample(t, u) else null
    }
    return if (out.size > 400) out.subList(out.size - 400, out.size).toList() else out
}
