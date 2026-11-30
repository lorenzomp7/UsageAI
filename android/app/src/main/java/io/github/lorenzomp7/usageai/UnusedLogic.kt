package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/*
 * Avviso di quota non usata prima del reset (mod. 5). Logica pura, niente Android.
 * È la stessa dell'app Windows: unused_alert in core.py.
 */

/**
 * «Ti resta il 65% e si azzera tra 10 ore», o null.
 * - Settimana o mese: mancano al massimo [AlertSettings.unusedLongHours] ore al reset e resta più del
 *   [AlertSettings.unusedLongPct]%.
 * - Sessioni brevi: mancano al massimo [AlertSettings.unusedShortMinutes] minuti e resta più del
 *   [AlertSettings.unusedShortPct]%.
 * Null per le righe informative, senza ora di reset o con il reset già passato.
 * «Una volta per finestra» lo decide evaluate con [WindowState.unusedNotified].
 */
fun unusedAlert(
    w: UsageWindow,
    now: Instant,
    settings: AlertSettings,
    zone: ZoneId = ZoneId.systemDefault(),
): Alert? {
    if (w.isInfo) return null
    val reset: Instant = w.resetsAt ?: return null
    if (!reset.isAfter(now)) return null
    val minutes: Long = Duration.between(now, reset).toMinutes()
    val left: Double = 100.0 - w.utilization
    val due: Boolean = if (w.isLong) {
        minutes <= settings.unusedLongHours * 60L && left > settings.unusedLongPct
    } else {
        minutes <= settings.unusedShortMinutes.toLong() && left > settings.unusedShortPct
    }
    if (!due) return null
    val r: String = formatReset(reset, now, zone)
    return Alert(
        key = w.key + ":unused",
        title = "${w.fullLabel}: ancora ${roundHalfUp(left)}% da usare",
        text = r.replaceFirstChar { it.uppercaseChar() } + ". Quello che non usi prima del reset va perso.",
    )
}
