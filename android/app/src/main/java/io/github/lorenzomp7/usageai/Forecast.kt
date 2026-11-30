package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Previsione di esaurimento al ritmo attuale (mod. 1) e previsione del servizio (mod. 56). Logica pura.
 *
 * Proiezione lineare dall'inizio della finestra: ritmo = % usata / tempo passato, quindi
 * % al reset = utilizzo × durata / tempo passato. «Finisci prima del reset» solo se supera il 100%.
 * Con lo storico (mod. 54) si usa prima il ritmo recente (ultime 24 h, sessioni ultimi 30 min), poi quello medio;
 * il ritmo recente solo se la durata della finestra è nota.
 * Con meno di 7 giorni di uso (mod. 3) i tempi dei periodi lunghi contano solo i giorni di uso.
 * Stessa logica di windows/usageai/forecast.py (calcoli in millisecondi, nello stesso ordine).
 */

enum class ForecastSource { OWN, SERVICE }

/** Su quale ritmo si basa la previsione propria (mod. 54). */
enum class ForecastBasis { AVERAGE, RECENT }

data class Forecast(
    val atReset: Double?,          // % prevista al reset; null se il servizio dà solo l'ora di esaurimento
    val runsOutAt: Instant?,       // non null = finisce prima del reset (esaurita: = now)
    val exhausted: Boolean = false,
    val source: ForecastSource = ForecastSource.OWN,
    val basis: ForecastBasis = ForecastBasis.AVERAGE,
)

/** Sotto questa percentuale l'avviso «finisci prima del reset» non scatta. */
const val FORECAST_ALERT_MIN_UTILIZATION = 20.0

/** Niente previsione all'inizio della finestra: primo 10% per le lunghe, 15 minuti per le sessioni. */
private const val FORECAST_MIN_SHORT_MS = 15.0 * 60.0 * 1000.0

/** Sopra questa % prevista al reset la frase non dice più «nessun problema» ma «al limite». */
private const val FORECAST_TIGHT_PCT = 90

/** Da quanti secondi di distanza si aggiunge la data (gg/mm), come formatReset. */
private const val FORECAST_DATE_FROM_S = 6L * 24 * 3600

private val FORECAST_DAYS = listOf("lun", "mar", "mer", "gio", "ven", "sab", "dom")

// ---------- numeri e articoli ----------

/** Intero più vicino, .5 per eccesso. Uguale a math.floor(x + 0.5) di forecast.py. */
fun roundPct(v: Double): Int = floor(v + 0.5).toInt()

/** Vero se il numero, letto in italiano, comincia per vocale: uno, otto, undici, ottanta…, ottocento… */
internal fun readsWithVowel(n: Int): Boolean = when {
    n >= 1000 -> n / 1000 != 1 && readsWithVowel(n / 1000)   // mille: consonante; ottomila: vocale
    n >= 100 -> n / 100 == 8                                  // cento, duecento…: consonante; ottocento: vocale
    else -> n == 1 || n == 8 || n == 11 || n in 80..89
}

/** Percentuale con l'articolo: «lo 0%», «l'8%», «l'11%», «l'80%», «il 23%». Come pct_articolo in forecast.py. */
fun pctArticolo(n: Int): String = when {
    n == 0 -> "lo 0%"
    n > 0 && readsWithVowel(n) -> "l'$n%"
    else -> "il $n%"
}

/** Percentuale con la preposizione «a»: «allo 0%», «all'80%», «al 23%». Come pct_al in forecast.py. */
fun pctAl(n: Int): String = when {
    n == 0 -> "allo 0%"
    n > 0 && readsWithVowel(n) -> "all'$n%"
    else -> "al $n%"
}

// ---------- calcolo ----------

fun forecast(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Forecast? {
    if (w.isInfo) return null
    val reset: Instant = w.resetsAt ?: return null
    if (!reset.isAfter(now)) return null
    val util: Double = w.utilization
    if (util >= 100.0) return Forecast(atReset = util, runsOutAt = now, exhausted = true)
    val remainingMs: Double = Duration.between(now, reset).toMillis().toDouble()

    // Un'ora di esaurimento del servizio già passata (e utilizzo sotto il 100%) è vecchia: vale il calcolo proprio.
    val vendorTime: Instant? = w.vendorRunsOutAt
    if (vendorTime != null && !vendorTime.isBefore(now)) {
        return if (vendorTime.isBefore(reset)) {
            Forecast(atReset = null, runsOutAt = vendorTime, source = ForecastSource.SERVICE)
        } else {
            Forecast(atReset = null, runsOutAt = null, source = ForecastSource.SERVICE)
        }
    }
    val p: Double? = w.vendorAtReset
    if (p != null) {
        val ms: Double = (100.0 - util) * remainingMs / (p - util)
        val runsOut: Instant? = if (p > 100.0 && p > util && ms.isFinite()) now.plusMillis(ms.roundToLong()) else null
        return Forecast(atReset = p, runsOutAt = runsOut, source = ForecastSource.SERVICE)
    }

    // Giorni di uso (mod. 3): solo per i periodi lunghi; con 7 i tempi sono quelli veri.
    val wd: Int = if (w.isLong && w.workDays < 7) w.workDays else 7
    val len: Duration? = w.length
    var lengthMs = 0.0
    var elapsedMs = 0.0
    if (len != null) {
        if (wd < 7) {
            val start: Instant = reset.minus(len)
            lengthMs = workMillis(start, reset, wd, zone).toDouble()
            elapsedMs = workMillis(start, now, wd, zone).toDouble()
        } else {
            lengthMs = len.toMillis().toDouble()
            elapsedMs = lengthMs - remainingMs
        }
        if (lengthMs <= 0.0) return null
        val minimum: Double = if (w.isLong) lengthMs / 10.0 else FORECAST_MIN_SHORT_MS
        if (elapsedMs < minimum) return null
    }

    // Ritmo recente (mod. 54): punti all'ora (di uso) delle ultime 24 h o degli ultimi 30 min.
    // Solo con la durata nota: senza, la previsione propria non c'è (come prima della mod. 54).
    val rate: Double? = w.recentPerHour?.takeIf { it.isFinite() && it >= 0.0 && len != null }
    if (rate != null) {
        val leftMs: Double = if (wd < 7) workMillis(now, reset, wd, zone).toDouble() else remainingMs
        val atReset: Double = util + rate * leftMs / 3_600_000.0
        val runsOut: Instant? = if (atReset > 100.0 && rate > 0.0) {
            val ms: Double = (100.0 - util) / rate * 3_600_000.0
            if (ms.isFinite()) plusWorkMillis(now, ms.roundToLong(), wd, zone) else null
        } else null
        return Forecast(atReset = atReset, runsOutAt = runsOut, basis = ForecastBasis.RECENT)
    }

    if (len == null) return null
    val atReset: Double = util * lengthMs / elapsedMs
    val runsOut: Instant? = if (atReset > 100.0 && util > 0.0) {
        val ms: Double = (100.0 - util) * elapsedMs / util
        if (ms.isFinite()) plusWorkMillis(now, ms.roundToLong(), wd, zone) else null
    } else null
    return Forecast(atReset = atReset, runsOutAt = runsOut)
}

/**
 * % prevista al reset. Se il servizio dà solo l'ora di esaurimento (anche dopo il reset), la % equivalente
 * allo stesso ritmo (la formula inversa di quella che ricava l'ora dalla %). Null se non si può dire.
 */
private fun projectedAtReset(w: UsageWindow, f: Forecast, now: Instant): Double? {
    f.atReset?.let { return it }
    val out: Instant = f.runsOutAt ?: (if (f.source == ForecastSource.SERVICE) w.vendorRunsOutAt else null) ?: return null
    val reset: Instant = w.resetsAt ?: return null
    val toOutMs: Double = Duration.between(now, out).toMillis().toDouble()
    if (toOutMs <= 0.0) return Double.POSITIVE_INFINITY
    val remainingMs: Double = Duration.between(now, reset).toMillis().toDouble()
    return w.utilization + (100.0 - w.utilization) * remainingMs / toOutMs
}

// ---------- testi ----------

/** «gio», oppure «gio 03/12» se manca una settimana o quasi (6 giorni o più), come formatReset. */
private fun dayName(t: Instant, now: Instant, zone: ZoneId): String {
    val z = t.atZone(zone)
    val day: String = FORECAST_DAYS[z.dayOfWeek.value - 1]
    return if (Duration.between(now, t).seconds >= FORECAST_DATE_FROM_S) "%s %02d/%02d".format(day, z.dayOfMonth, z.monthValue)
    else day
}

private fun hhmm(t: Instant, zone: ZoneId): String {
    val z = t.atZone(zone)
    return "%02d:%02d".format(z.hour, z.minute)
}

private fun dayTime(t: Instant, now: Instant, zone: ZoneId): String = dayName(t, now, zone) + " " + hhmm(t, zone)

/** Frase della previsione [f] (propria o del servizio), senza la frase libera del servizio. */
private fun sentence(w: UsageWindow, f: Forecast, now: Instant, zone: ZoneId): String? {
    val reset: Instant = w.resetsAt ?: return null
    val runsOut: Instant? = f.runsOutAt
    val atReset: Double? = f.atReset
    // Su cosa si basa (mod. 54): il ritmo recente dice il tempo che copre davvero, quello medio resta «attuale».
    val basis: String = if (f.basis == ForecastBasis.RECENT) recentBasis(w) else "Al ritmo attuale"
    val s: String = when {
        f.exhausted -> "Esaurita: torna disponibile al reset di ${dayTime(reset, now, zone)}"
        runsOut != null -> "$basis finisci ${dayName(runsOut, now, zone)} verso le ${hhmm(runsOut, zone)}, " +
            "prima del reset di ${dayTime(reset, now, zone)}"
        atReset != null -> {
            val n: Int = roundPct(atReset)
            "$basis arrivi al reset di ${dayTime(reset, now, zone)} con circa ${pctArticolo(n)}: " +
                (if (n > FORECAST_TIGHT_PCT) "al limite" else "nessun problema")
        }
        else -> {
            // Il servizio dà solo un'ora dopo il reset: niente %, ma se ci arrivi quasi al 100% è «al limite».
            val eq: Double? = projectedAtReset(w, f, now)
            "Al ritmo attuale arrivi al reset di ${dayTime(reset, now, zone)}: " +
                (if (eq != null && roundPct(eq) > FORECAST_TIGHT_PCT) "al limite" else "nessun problema")
        }
    }
    if (f.source != ForecastSource.SERVICE) return s
    val name: String = PROVIDER_NAMES[w.provider] ?: w.provider
    return "Previsione di $name: " + s.substring(0, 1).lowercase() + s.substring(1)
}

/**
 * «Al ritmo delle ultime 24 h», oppure il tempo vero coperto dal ritmo recente quando c'è stato un buco
 * nello storico: «delle ultime 30 h», «degli ultimi 3 giorni»; per le sessioni «degli ultimi 30 min».
 */
private fun recentBasis(w: UsageWindow): String {
    val h: Double = w.recentHours ?: return if (w.isLong) "Al ritmo delle ultime 24 h" else "Al ritmo degli ultimi 30 min"
    return when {
        !w.isLong -> "Al ritmo degli ultimi ${roundPct(h * 60.0)} min"
        h < 47.5 -> "Al ritmo delle ultime ${roundPct(h)} h"
        else -> "Al ritmo degli ultimi ${roundPct(h / 24.0)} giorni"
    }
}

/** Frase intera per l'app. */
fun forecastText(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String? {
    val f: Forecast? = forecast(w, now, zone)
    val vendorText: String? = w.vendorText
    if ((f == null || f.source == ForecastSource.OWN) && vendorText != null) {
        return "Previsione di ${PROVIDER_NAMES[w.provider] ?: w.provider}: $vendorText"
    }
    if (f == null) return null
    return sentence(w, f, now, zone)
}

/** Versione breve (sottotitolo del widget). */
fun forecastShort(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String? {
    val f: Forecast = forecast(w, now, zone) ?: return null
    val runsOut: Instant? = f.runsOutAt
    val atReset: Double? = f.atReset
    return when {
        f.exhausted -> w.resetsAt?.let { "Esaurita fino a ${dayTime(it, now, zone)}" } ?: "Esaurita"
        runsOut != null -> "Finisci ${dayTime(runsOut, now, zone)}, prima del reset"
        atReset != null -> "Arrivi al reset con circa ${pctArticolo(roundPct(atReset))}"
        else -> "Arrivi al reset"
    }
}

/**
 * Sottotitolo di una riga del widget. Regola unica: esaurita o che finisce prima del reset → la previsione
 * breve («Esaurita fino a ven 17:00», «Finisci gio 16:00, prima del reset»); altrimenti per i periodi lunghi
 * «oggi…», poi la previsione, poi il reset; per le sessioni il reset.
 */
fun widgetSubtitle(w: UsageWindow, ws: WindowState?, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
    val f: Forecast? = forecast(w, now, zone)
    if (w.utilization >= 100.0 || f?.runsOutAt != null) {
        return forecastShort(w, now, zone) ?: if (w.utilization >= 100.0) "Esaurita" else formatReset(w.resetsAt, now, zone)
    }
    if (!w.isLong) return formatReset(w.resetsAt, now, zone)
    return todayText(w, ws)?.replaceFirstChar { it.uppercase() }
        ?: forecastShort(w, now, zone)
        ?: formatReset(w.resetsAt, now, zone)
}

/**
 * Avviso «finisci prima del reset», o null. Scatta solo se la % prevista al reset supera 100 + [margin]
 * (il margine del ritmo) e l'utilizzo è almeno il 20%. Chi lo chiama decide se è già stato dato.
 * Il testo usa sempre la previsione calcolata (propria o del servizio), mai la frase libera del servizio.
 */
fun forecastAlert(
    w: UsageWindow,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
    margin: Int = AlertSettings().paceMargin,
): Alert? {
    val f: Forecast = forecast(w, now, zone) ?: return null
    if (f.exhausted || f.runsOutAt == null || w.utilization < FORECAST_ALERT_MIN_UTILIZATION) return null
    val projected: Double = projectedAtReset(w, f, now) ?: return null
    if (projected <= 100.0 + margin) return null
    val text: String = sentence(w, f, now, zone) ?: return null
    val body: String = if (text.endsWith(".")) text else "$text."
    // Mod. 38: se finisci entro un'ora l'avviso passa anche nelle ore di silenzio.
    val runsOut: Instant = f.runsOutAt
    return Alert(
        key = w.key + ":forecast",
        title = "${w.fullLabel}: finisci prima del reset",
        text = "$body Ora sei ${pctAl(roundPct(w.utilization))}.",
        critical = Duration.between(now, runsOut).toMillis() < 3_600_000L,
    )
}
