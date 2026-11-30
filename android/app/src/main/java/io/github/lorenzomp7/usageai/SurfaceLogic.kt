package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * Logica pura del riquadro nelle Impostazioni rapide (mod. 22) e del widget ad anello (mod. 23).
 * Niente Android: si prova con JUnit. «La finestra più critica» arriva solo da Critical.kt.
 */

/** Sottotitolo del riquadro: «Claude 72%»; senza finestre «Errore» se c'è un errore, altrimenti «Nessun dato». */
fun tileSubtitle(windows: List<UsageWindow>, errors: Map<String, String>, now: Instant): String {
    val w = mostCritical(windows, now)
    if (w != null) return "${PROVIDER_NAMES[w.provider] ?: w.provider} ${w.utilization.roundToInt()}%"
    return if (errors.isNotEmpty()) "Errore" else "Nessun dato"
}

/** Vero se una finestra è arrivata alla soglia più bassa del suo tipo (brevi o lunghe), se quel tipo è acceso. */
fun overThreshold(windows: List<UsageWindow>, settings: AlertSettings): Boolean = windows.any { w ->
    if (w.isInfo) return@any false
    val lowest: Int? = if (w.isLong) {
        if (settings.longEnabled) settings.thresholdsLong.minOrNull() else null
    } else {
        if (settings.shortEnabled) settings.thresholdsShort.minOrNull() else null
    }
    lowest != null && w.utilization >= lowest
}

/**
 * Finestra da mostrare nel widget ad anello. [windowKey] vuota = la più critica del servizio;
 * se la finestra scelta non c'è più (o è solo informativa) si ripiega sulla più critica del servizio.
 */
fun ringPick(provider: String, windowKey: String, windows: List<UsageWindow>, now: Instant): UsageWindow? {
    if (windowKey.isNotEmpty()) {
        val chosen = windows.firstOrNull { it.provider == provider && it.key == windowKey && !it.isInfo }
        if (chosen != null) return chosen
    }
    return mostCriticalOf(provider, windows, now)
}

/** Riga in alto nel widget ad anello: «Claude · Settimana», con «⚠ » davanti se il servizio è in errore. */
fun ringTitle(provider: String, w: UsageWindow?, errors: Map<String, String>): String {
    val base = w?.fullLabel ?: (PROVIDER_NAMES[provider] ?: provider)
    return if (provider in errors) "⚠ $base" else base
}

/** Riga sotto l'anello: il motivo di criticità se c'è, altrimenti il reset in forma breve. */
fun ringSub(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
    criticalReason(w, now) ?: compactReset(w.resetsAt, now, zone)

private val RING_DAYS = listOf("lun", "mar", "mer", "gio", "ven", "sab", "dom")

/**
 * Reset in forma breve per il widget 2×2:
 * «nessun reset», «reset in corso», «reset tra 3 h 20 min» (o «reset tra 45 min»),
 * «reset ven 09:00» entro 6 giorni, «reset 29/09 09:00» più avanti (mesi).
 */
fun compactReset(resetsAt: Instant?, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
    if (resetsAt == null) return "nessun reset"
    val secs = Duration.between(now, resetsAt).seconds
    if (secs <= 0) return "reset in corso"
    val hours = secs / 3600
    val minutes = (secs % 3600) / 60
    if (hours < 24) return if (hours == 0L) "reset tra $minutes min" else "reset tra $hours h $minutes min"
    val t = resetsAt.atZone(zone)
    return if (hours < 24 * 6) "reset %s %02d:%02d".format(RING_DAYS[t.dayOfWeek.value - 1], t.hour, t.minute)
    else "reset %02d/%02d %02d:%02d".format(t.dayOfMonth, t.monthValue, t.hour, t.minute)
}

/** Colore dell'anello come ARGB (stessi colori dell'icona di Windows, icon.py): verde, arancione, rosso. */
fun ringColor(util: Double): Int = when {
    util < 60.0 -> 0xFF2EA043.toInt()
    util < 85.0 -> 0xFFE68C14.toInt()
    else -> 0xFFD2322D.toInt()
}

/** Ampiezza dell'arco in gradi: 360 × utilizzo/100, fra 0 e 360. */
fun ringSweep(util: Double): Float = (360.0 * (util / 100.0).coerceIn(0.0, 1.0)).toFloat()
