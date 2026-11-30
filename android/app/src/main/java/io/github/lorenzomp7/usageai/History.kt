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
 * - Si tengono le ultime 26 ore (periodi lunghi) o l'ultima ora (sessioni), al massimo 400 campioni.
 * - L'ultimo campione è sempre la lettura più recente; quelli prima restano ad almeno 4 minuti l'uno dall'altro.
 * - Ritmo recente: periodi lunghi sulle ultime 24 h (servono almeno 6 h di dati), sessioni sugli ultimi
 *   30 min (almeno 15 min di dati).
 */

/** Un campione: istante in millisecondi e % usata. */
data class Sample(val t: Long, val u: Double)

/** Aggiunge la lettura [util] di [now] e toglie i campioni troppo vecchi. Non cambia [samples]. */
fun addSample(samples: List<Sample>, now: Instant, util: Double, isLong: Boolean): List<Sample> {
    val keepMs: Long = if (isLong) 26L * 3_600_000L else 3_600_000L
    val minGapMs: Long = 4L * 60_000L
    val t: Long = now.toEpochMilli()
    val out: MutableList<Sample> = samples.filter { it.t >= t - keepMs && it.t <= t }.toMutableList()
    if (!util.isFinite()) return out
    // L'ultimo campione a meno di 4 minuti dal penultimo era provvisorio: lo sostituisce quello nuovo.
    if (out.size >= 2 && out[out.size - 1].t - out[out.size - 2].t < minGapMs) out.removeAt(out.size - 1)
    out.add(Sample(t, util))
    return if (out.size > 400) out.subList(out.size - 400, out.size).toList() else out
}

/** Punti all'ora negli ultimi 24 h (o 30 min), oppure null se i dati non bastano. */
fun recentPerHour(
    samples: List<Sample>,
    now: Instant,
    isLong: Boolean,
    workDays: Int = 7,
    zone: ZoneId = ZoneId.systemDefault(),
): Double? {
    val last: Sample = samples.lastOrNull() ?: return null
    val backMs: Long = if (isLong) 24L * 3_600_000L else 30L * 60_000L
    val minSpanMs: Long = if (isLong) 6L * 3_600_000L else 15L * 60_000L
    val from: Long = now.toEpochMilli() - backMs
    val ref: Sample = samples.firstOrNull { it.t >= from && it.t < last.t } ?: return null
    val spanMs: Long = if (isLong && workDays < 7) {
        workMillis(Instant.ofEpochMilli(ref.t), Instant.ofEpochMilli(last.t), workDays, zone)
    } else last.t - ref.t
    if (spanMs < minSpanMs) return null
    val rate: Double = maxOf(0.0, last.u - ref.u) / (spanMs / 3_600_000.0)
    return if (rate.isFinite()) rate else null
}

/** La finestra con il ritmo recente e i giorni di uso (solo per i periodi lunghi; le sessioni restano a 7). */
fun enrichWindow(
    w: UsageWindow,
    ws: WindowState?,
    workDays: Int,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
): UsageWindow {
    if (w.isInfo) return w
    val wd: Int = if (w.isLong && workDays in 4..6) workDays else 7
    val recent: Double? = ws?.let { recentPerHour(it.samples, now, w.isLong, wd, zone) }
    return w.copy(recentPerHour = recent, workDays = wd)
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
