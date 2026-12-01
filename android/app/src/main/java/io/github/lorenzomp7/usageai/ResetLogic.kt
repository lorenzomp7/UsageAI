package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant
import kotlin.math.floor

/*
 * Avviso di reset avvenuto (mod. 4) e ora del prossimo controllo per l'allarme (mod. 57).
 * Logica pura, niente Android. È la stessa dell'app Windows: reset_alert, next_reset_check,
 * forget_provider e round_half_up in core.py.
 */

/** Il reset è confermato se prima la finestra era almeno all'80%… */
const val RESET_ALERT_MIN_BEFORE = 80.0
/** …e ora è scesa di almeno 30 punti. */
const val RESET_ALERT_MIN_DROP = 30.0
/** Un calo che arriva più di 5 minuti prima del vecchio reset non è un reset (cambio account, risposta difettosa). */
val RESET_ALERT_EARLY: Duration = Duration.ofMinutes(5)
/** Oltre 12 ore dopo il vecchio reset l'avviso non serve più (PC spento, servizio disattivato a lungo). */
val RESET_ALERT_MAX_LATE: Duration = Duration.ofHours(12)
// Calo sospetto nella stessa finestra prima del reset: se dura più di 60 minuti è vero (cambio di piano a metà
// periodo, limiti azzerati dal servizio) e si accetta; nell'ultima ora prima del reset invece no (il servizio
// azzera il consumo prima di aggiornare l'ora: deve restare l'avviso di reset).
val DROP_ACCEPT_AFTER: Duration = Duration.ofMinutes(60)
val DROP_HOLD_BEFORE_RESET: Duration = Duration.ofHours(1)
// Se tra due letture sospette passano più di 30 minuti (telefono in Doze, PC spento) il calo non si può dire
// continuo: si riparte a contare da capo.
val DROP_MAX_GAP: Duration = Duration.ofMinutes(30)

/** L'allarme suona un minuto dopo il reset. */
val RESET_ALARM_DELAY: Duration = Duration.ofMinutes(1)
/** Se il reset è passato da poco ma il dato non è ancora cambiato, si riprova dopo 2 minuti… */
val RESET_ALARM_RETRY: Duration = Duration.ofMinutes(2)
/** …ma solo fino a 10 minuti dopo il reset. */
val RESET_ALARM_GRACE: Duration = Duration.ofMinutes(10)

/** Arrotondamento con .5 per eccesso, uguale a round_half_up di core.py. */
fun roundHalfUp(v: Double): Int = floor(v + 0.5).toInt()

/**
 * Avviso «di nuovo disponibile» quando una finestra quasi esaurita si è azzerata.
 * [old] è lo stato salvato al controllo precedente. Vale sia quando è iniziata una finestra nuova sia
 * quando il servizio azzera il consumo prima di aggiornare l'ora di reset (stessa finestra, reset passato).
 * Scatta una volta sola per reset: [WindowState.resetAlerted] ricorda il resetsAt già avvisato.
 */
fun resetAlert(w: UsageWindow, old: WindowState, now: Instant): Alert? {
    if (w.isInfo) return null
    val before: Double = old.lastUtil ?: return null
    if (before < RESET_ALERT_MIN_BEFORE) return null
    if (w.utilization > before - RESET_ALERT_MIN_DROP) return null
    val oldReset: Instant = parseInstant(old.resetsAt) ?: return null
    // Troppo presto: il vecchio reset non è ancora arrivato.
    if (now.isBefore(oldReset.minus(RESET_ALERT_EARLY))) return null
    // Stessa finestra (ora di reset invariata): conta solo se l'ora di reset è passata.
    if (sameWindow(old.resetsAt, w.resetsAt) && now.isBefore(oldReset)) return null
    // Troppo tardi: il reset è di molte ore fa.
    if (Duration.between(oldReset, now) > RESET_ALERT_MAX_LATE) return null
    // Già avvisato per questo reset.
    if (old.resetAlerted != null && sameWindow(old.resetAlerted, oldReset)) return null
    val next: String = w.resetsAt?.let { " Prossimo " + formatReset(it, now) } ?: ""
    return Alert(
        key = w.key + ":reset",
        title = "${w.fullLabel}: di nuovo disponibile",
        text = "Il limite si è azzerato (utilizzo: ${roundHalfUp(w.utilization)}%, " +
            "prima ${roundHalfUp(before)}%).$next",
    )
}

/**
 * Calo di almeno 30 punti nella stessa finestra, prima dell'ora del reset: è una risposta difettosa
 * (es. 0% per un momento), quindi l'ultimo consumo salvato non va abbassato, o l'avviso vero andrebbe perso.
 */
fun dropBeforeReset(w: UsageWindow, old: WindowState, now: Instant): Boolean {
    val before: Double = old.lastUtil ?: return false
    if (w.utilization > before - RESET_ALERT_MIN_DROP) return false
    val oldReset: Instant = parseInstant(old.resetsAt) ?: return false
    return now.isBefore(oldReset)
}

/**
 * Quando far partire il prossimo controllo per l'avviso di reset, o null.
 * Contano solo le finestre quasi esaurite (almeno all'80%) con un orario di reset. Con [state] vale
 * anche l'ultimo consumo salvato (se una risposta difettosa ha mostrato un calo prima del reset).
 */
fun nextResetAlarmAt(windows: List<UsageWindow>, now: Instant, state: Map<String, WindowState> = emptyMap()): Instant? {
    var best: Instant? = null
    for (w in windows) {
        if (w.isInfo) continue
        val util: Double = maxOf(w.utilization, state[w.key]?.lastUtil ?: 0.0)
        if (util < RESET_ALERT_MIN_BEFORE) continue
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

/** L'allarme del reset serve solo con l'avviso di reset, le notifiche e il controllo in background accesi. */
fun shouldScheduleResetAlarm(settings: AlertSettings, notificationsEnabled: Boolean, backgroundEnabled: Boolean): Boolean =
    settings.resetEnabled && notificationsEnabled && backgroundEnabled

/**
 * Credenziale cambiata (forse un altro account): dimentica solo l'ultimo consumo delle finestre di [provider],
 * così il calo verso il nuovo account non sembra un reset. Soglie già avvisate, ritmo e quota di oggi restano:
 * con lo stesso account non tornano avvisi già dati.
 */
fun forgetLastUtil(state: Map<String, WindowState>, provider: String): Map<String, WindowState> =
    state.mapValues { (k, v) -> if (k.startsWith("$provider:") && (isAccountId(provider) || !k.startsWith("$provider:@"))) v.copy(lastUtil = null) else v }   // il principale non tocca gli account
