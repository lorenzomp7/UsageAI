package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Avviso di reset avvenuto (mod. 4) e ora del prossimo controllo per l'allarme (mod. 57).
 * Logica pura, niente Android. È la stessa dell'app Windows: reset_alert e next_reset_check in core.py.
 */

/** Il reset è confermato se prima la finestra era almeno all'80%… */
const val RESET_ALERT_MIN_BEFORE = 80.0
/** …e ora è scesa di almeno 30 punti. */
const val RESET_ALERT_MIN_DROP = 30.0

/** L'allarme suona un minuto dopo il reset. */
val RESET_ALARM_DELAY: Duration = Duration.ofMinutes(1)
/** Se il reset è passato da poco ma il dato non è ancora cambiato, si riprova dopo 2 minuti… */
val RESET_ALARM_RETRY: Duration = Duration.ofMinutes(2)
/** …ma solo fino a 10 minuti dopo il reset. */
val RESET_ALARM_GRACE: Duration = Duration.ofMinutes(10)
/** Stessa tolleranza di UsageLogic.kt per dire che due orari di reset sono la stessa finestra. */
private val RESET_SAME_TOLERANCE: Duration = Duration.ofMinutes(30)

/** Come sameWindow di UsageLogic.kt (che è privata): due orari entro 30 minuti sono lo stesso reset. */
private fun sameResetTime(a: Instant?, b: Instant?): Boolean {
    if (a == null || b == null) return false
    return abs(Duration.between(a, b).toMillis()) <= RESET_SAME_TOLERANCE.toMillis()
}

/**
 * Avviso «di nuovo disponibile» quando una finestra quasi esaurita si è azzerata.
 * Da chiamare solo quando è iniziata una finestra nuova ([old] è lo stato della finestra precedente).
 * Scatta una volta sola per reset: [WindowState.resetAlerted] ricorda il resetsAt già avvisato.
 */
fun resetAlert(w: UsageWindow, old: WindowState, now: Instant): Alert? {
    if (w.isInfo) return null
    val before: Double = old.lastUtil ?: return null
    if (before < RESET_ALERT_MIN_BEFORE) return null
    if (w.utilization > before - RESET_ALERT_MIN_DROP) return null
    val oldReset: Instant = parseInstant(old.resetsAt) ?: return null
    if (sameResetTime(parseInstant(old.resetAlerted), oldReset)) return null
    val next: String = w.resetsAt?.let { " Prossimo " + formatReset(it, now) } ?: ""
    return Alert(
        key = w.key + ":reset",
        title = "${w.fullLabel}: di nuovo disponibile",
        text = "Il limite si è azzerato: ora sei al ${w.utilization.roundToInt()}% " +
            "(prima ${before.roundToInt()}%).$next",
    )
}

/**
 * Quando far partire il prossimo controllo per l'avviso di reset, o null.
 * Contano solo le finestre quasi esaurite (almeno all'80%) con un orario di reset.
 */
fun nextResetAlarmAt(windows: List<UsageWindow>, now: Instant): Instant? {
    var best: Instant? = null
    for (w in windows) {
        if (w.isInfo || w.utilization < RESET_ALERT_MIN_BEFORE) continue
        val reset: Instant = w.resetsAt ?: continue
        var at: Instant = reset.plus(RESET_ALARM_DELAY)
        if (!at.isAfter(now)) {
            if (Duration.between(reset, now) <= RESET_ALARM_GRACE) at = now.plus(RESET_ALARM_RETRY) else continue
        }
        val current = best
        if (current == null || at.isBefore(current)) best = at
    }
    return best
}
