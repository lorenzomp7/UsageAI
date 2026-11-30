package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Previsione di esaurimento al ritmo attuale (mod. 1) e previsione del servizio (mod. 56). Logica pura.
 *
 * Proiezione lineare dall'inizio della finestra: ritmo = % usata / tempo passato, quindi
 * % al reset = utilizzo × durata / tempo passato. «Finisci prima del reset» solo se supera il 100%.
 * Stessa logica di windows/usageai/forecast.py (calcoli in millisecondi, nello stesso ordine).
 */

enum class ForecastSource { OWN, SERVICE }

data class Forecast(
    val atReset: Double?,          // % prevista al reset; null se il servizio dà solo l'ora di esaurimento
    val runsOutAt: Instant?,       // non null = finisce prima del reset (esaurita: = now)
    val exhausted: Boolean = false,
    val source: ForecastSource = ForecastSource.OWN,
)

/** Sotto questa percentuale l'avviso «finisci prima del reset» non scatta. */
const val FORECAST_ALERT_MIN_UTILIZATION = 20.0

/** Niente previsione all'inizio della finestra: primo 10% per le lunghe, 15 minuti per le sessioni. */
private const val FORECAST_MIN_SHORT_MS = 15.0 * 60.0 * 1000.0

private val FORECAST_DAYS = listOf("lun", "mar", "mer", "gio", "ven", "sab", "dom")

fun forecast(w: UsageWindow, now: Instant): Forecast? {
    if (w.isInfo) return null
    val reset: Instant = w.resetsAt ?: return null
    if (!reset.isAfter(now)) return null
    val util: Double = w.utilization
    if (util >= 100.0) return Forecast(atReset = util, runsOutAt = now, exhausted = true)
    val remainingMs: Double = Duration.between(now, reset).toMillis().toDouble()

    val vendorTime: Instant? = w.vendorRunsOutAt
    if (vendorTime != null) {
        return if (vendorTime.isBefore(reset)) {
            val at: Instant = if (vendorTime.isBefore(now)) now else vendorTime
            Forecast(atReset = null, runsOutAt = at, source = ForecastSource.SERVICE)
        } else {
            Forecast(atReset = null, runsOutAt = null, source = ForecastSource.SERVICE)
        }
    }
    val p: Double? = w.vendorAtReset
    if (p != null) {
        val runsOut: Instant? = if (p > 100.0 && p > util) {
            now.plusMillis(((100.0 - util) * remainingMs / (p - util)).roundToLong())
        } else null
        return Forecast(atReset = p, runsOutAt = runsOut, source = ForecastSource.SERVICE)
    }

    val len: Duration = w.length ?: return null
    val lengthMs: Double = len.toMillis().toDouble()
    if (lengthMs <= 0.0) return null
    val elapsedMs: Double = lengthMs - remainingMs
    val minimum: Double = if (w.isLong) lengthMs / 10.0 else FORECAST_MIN_SHORT_MS
    if (elapsedMs < minimum) return null
    val atReset: Double = util * lengthMs / elapsedMs
    val runsOut: Instant? = if (atReset > 100.0 && util > 0.0) {
        now.plusMillis(((100.0 - util) * elapsedMs / util).roundToLong())
    } else null
    return Forecast(atReset = atReset, runsOutAt = runsOut)
}

private fun dayName(t: Instant, zone: ZoneId): String = FORECAST_DAYS[t.atZone(zone).dayOfWeek.value - 1]

private fun hhmm(t: Instant, zone: ZoneId): String {
    val z = t.atZone(zone)
    return "%02d:%02d".format(z.hour, z.minute)
}

private fun dayTime(t: Instant, zone: ZoneId): String = dayName(t, zone) + " " + hhmm(t, zone)

/** Frase intera per l'app. */
fun forecastText(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String? {
    val f: Forecast? = forecast(w, now)
    val name: String = PROVIDER_NAMES[w.provider] ?: w.provider
    val vendorText: String? = w.vendorText
    if ((f == null || f.source == ForecastSource.OWN) && vendorText != null) return "Previsione di $name: $vendorText"
    if (f == null) return null
    val reset: Instant = w.resetsAt ?: return null
    val runsOut: Instant? = f.runsOutAt
    val atReset: Double? = f.atReset
    val sentence: String = when {
        f.exhausted -> "Esaurita: torna disponibile al reset di ${dayTime(reset, zone)}"
        runsOut != null -> "Al ritmo attuale finisci ${dayName(runsOut, zone)} verso le ${hhmm(runsOut, zone)}, " +
            "prima del reset di ${dayTime(reset, zone)}"
        atReset != null -> "Al ritmo attuale arrivi al reset di ${dayTime(reset, zone)} con circa il " +
            "${atReset.roundToInt()}%: nessun problema"
        else -> "Al ritmo attuale arrivi al reset di ${dayTime(reset, zone)}: nessun problema"
    }
    return if (f.source == ForecastSource.SERVICE) {
        "Previsione di $name: " + sentence.substring(0, 1).lowercase() + sentence.substring(1)
    } else sentence
}

/** Versione breve (sottotitolo del widget). */
fun forecastShort(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String? {
    val f: Forecast = forecast(w, now) ?: return null
    val runsOut: Instant? = f.runsOutAt
    val atReset: Double? = f.atReset
    return when {
        f.exhausted -> "Esaurita"
        runsOut != null -> "Finisci ${dayTime(runsOut, zone)}, prima del reset"
        atReset != null -> "Arrivi al reset con circa il ${atReset.roundToInt()}%"
        else -> "Arrivi al reset"
    }
}

/** Avviso «finisci prima del reset», o null. Chi lo chiama decide se è già stato dato. */
fun forecastAlert(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Alert? {
    val f: Forecast = forecast(w, now) ?: return null
    if (f.exhausted || f.runsOutAt == null || w.utilization < FORECAST_ALERT_MIN_UTILIZATION) return null
    val text: String = forecastText(w, now, zone) ?: return null
    return Alert(
        key = w.key + ":forecast",
        title = "${w.fullLabel}: finisci prima del reset",
        text = "$text. Ora sei al ${w.utilization.roundToInt()}%.",
    )
}
