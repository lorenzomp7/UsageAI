package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Logica pura del riquadro nelle Impostazioni rapide (mod. 22) e del widget ad anello (mod. 23).
 * Niente Android: si prova con JUnit. «La finestra più critica» arriva solo da Critical.kt.
 */

/**
 * Percentuale da mostrare: sotto il 100 per difetto (99,6 → «99%», così non sembra esaurita),
 * da 100 in su arrotondata («100%», «120%»).
 */
fun pctLabel(util: Double): String {
    val v = if (util >= 100.0) util.roundToInt() else floor(util).toInt().coerceAtLeast(0)
    return "$v%"
}

/** Sottotitolo del riquadro: «72% · Claude»; senza finestre «Errore» se c'è un errore, altrimenti «Nessun dato». */
fun tileSubtitle(windows: List<UsageWindow>, errors: Map<String, String>, now: Instant): String {
    val w = mostCritical(windows, now)
    if (w != null) return "${pctLabel(w.utilization)} · ${PROVIDER_NAMES[w.provider] ?: w.provider}"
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

/** Prima riga del widget ad anello: il nome del servizio, con «⚠ » davanti se il servizio è in errore. */
fun ringService(provider: String, errors: Map<String, String>): String {
    val name = PROVIDER_NAMES[provider] ?: provider
    return if (provider in errors) "⚠ $name" else name
}

/** Motivo di criticità in forma breve per il 2×2 («finisce prima del reset» → «prima del reset»). */
fun shortReason(reason: String): String = reason.removePrefix("finisce ").trim()

/**
 * Riga sotto l'anello: sempre il reset in forma breve; se la finestra è critica il motivo va davanti,
 * es. «esaurita · ven 09:00», «prima del reset · tra 3 h».
 */
fun ringSub(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
    val reason = criticalReason(w, now) ?: return compactReset(w.resetsAt, now, zone)
    val whenText = compactWhen(w.resetsAt, now, zone) ?: return shortReason(reason)
    return "${shortReason(reason)} · $whenText"
}

/**
 * Quando arriva il reset, senza la parola «reset»: «in corso», «tra 45 min», «tra 3 h», «tra 3 h 20 min»,
 * «ven 09:00» entro 6 giorni (144 h), «29/09 09:00» più avanti (mesi). null se non c'è un reset.
 * I minuti sono arrotondati per eccesso (minimo 1), così non compare mai «0 min».
 */
fun compactWhen(resetsAt: Instant?, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String? {
    if (resetsAt == null) return null
    val secs = Duration.between(now, resetsAt).seconds
    if (secs <= 0) return "in corso"
    val totalMinutes = (secs + 59) / 60
    if (totalMinutes < 24 * 60) {
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return when {
            hours == 0L -> "tra $minutes min"
            minutes == 0L -> "tra $hours h"
            else -> "tra $hours h $minutes min"
        }
    }
    val t = resetsAt.atZone(zone)
    return if (secs < 144L * 3600) "%s %02d:%02d".format(DAYS_IT[t.dayOfWeek.value - 1], t.hour, t.minute)
    else "%02d/%02d %02d:%02d".format(t.dayOfMonth, t.monthValue, t.hour, t.minute)
}

/** Reset in forma breve: «nessun reset», «reset in corso», «reset tra 3 h 20 min», «reset ven 09:00», «reset 29/09 09:00». */
fun compactReset(resetsAt: Instant?, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
    compactWhen(resetsAt, now, zone)?.let { "reset $it" } ?: "nessun reset"

/** Colore dell'anello come ARGB (stessi colori dell'icona di Windows, icon.py): verde, arancione, rosso. */
fun ringColor(util: Double): Int = when {
    util < 60.0 -> 0xFF2EA043.toInt()
    util < 85.0 -> 0xFFE68C14.toInt()
    else -> 0xFFD2322D.toInt()
}

/** Ampiezza dell'arco in gradi: 360 × utilizzo/100, fra 0 e 360. */
fun ringSweep(util: Double): Float = (360.0 * (util / 100.0).coerceIn(0.0, 1.0)).toFloat()
