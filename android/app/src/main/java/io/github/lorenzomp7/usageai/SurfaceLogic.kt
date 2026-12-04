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
 * Finestra da mostrare nel widget ad anello. [provider] è un servizio («claude»: solo l'account principale) o un
 * account in più («claude:@2»: solo le sue finestre), come windowOwner (rev. 6, A5). [windowKey] vuota = la più
 * critica; se la finestra scelta non c'è più (o è solo informativa) si ripiega sulla più critica.
 */
fun ringPick(provider: String, windowKey: String, windows: List<UsageWindow>, now: Instant): UsageWindow? {
    if (windowKey.isNotEmpty()) {
        val chosen = windows.firstOrNull { windowOwner(it) == provider && it.key == windowKey && !it.isInfo }
        if (chosen != null) return chosen
    }
    return mostCriticalOfOwner(provider, windows, now)
}

/**
 * Prima riga del widget ad anello: [name] (il servizio, o «Claude · Lavoro» per un account in più), con «⚠ »
 * davanti se l'ultimo controllo di [provider] è fallito.
 */
fun ringService(provider: String, errors: Map<String, String>, name: String = PROVIDER_NAMES[provider] ?: provider): String =
    if (provider in errors) "⚠ $name" else name

/** Testi fissi del widget ad anello e del riquadro (provati in RiquadroWidgetTest: devono stare nel 2×2). */
object RingTexts {
    const val UPDATING = "Aggiorno…"
    const val WAITING_NETWORK = "In attesa di rete"
    const val TAP_REFRESH = "Tocca per aggiornare"
    const val TAP_CHOOSE = "Tocca per scegliere"
    const val TO_CONFIGURE = "Da configurare"
    const val NOT_CONFIGURED = "Non configurato"
    const val SERVICE_OFF = "Servizio spento"
    const val NONE_ACTIVE = "Nessuno attivo"   // mod. 63: «il più critico» senza servizi configurati e accesi
    const val ACCOUNT_CHANGED = "Account cambiato"   // revisione B3, punto 5: l'account scelto ha un altro nome
}

/** Motivo di criticità in forma breve per il 2×2 («finisce prima del reset» → «prima del reset»). */
fun shortReason(reason: String): String = reason.removePrefix("finisce ").trim()

/**
 * Riga sotto l'anello: sempre il reset in forma compatta. Se la finestra è critica il motivo va sulla
 * prima riga e il reset sulla seconda, es. «esaurita\nven 09:00», «prima del reset\ntra 3h20».
 */
fun ringSub(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
    ringSubFor(criticalReason(w, now), w.resetsAt, now, zone)

/** Come [ringSub], con il motivo già calcolato (null = nessun motivo). */
fun ringSubFor(reason: String?, resetsAt: Instant?, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
    if (reason == null) return compactReset(resetsAt, now, zone)
    val whenText = compactWhen(resetsAt, now, zone) ?: return shortReason(reason)
    return "${shortReason(reason)}\n$whenText"
}

/**
 * Quando arriva il reset, in forma compatta e senza la parola «reset»: «in corso», «tra 45 min»,
 * «tra 3h», «tra 3h20», «ven 09:00» entro 6 giorni (144 h), «29/09» più avanti (mesi).
 * null se non c'è un reset. I minuti sono arrotondati per eccesso (minimo 1), mai «0 min».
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
            minutes == 0L -> "tra ${hours}h"
            else -> "tra %dh%02d".format(hours, minutes)
        }
    }
    val t = resetsAt.atZone(zone)
    return if (secs < 144L * 3600) "%s %02d:%02d".format(DAYS_IT[t.dayOfWeek.value - 1], t.hour, t.minute)
    else "%02d/%02d".format(t.dayOfMonth, t.monthValue)
}

/** Reset in forma compatta: «nessun reset», «reset in corso», «reset tra 3h20», «reset ven 09:00», «reset 29/09». */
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

// ---------- mod. 63: widget 2×2 «il più critico fra tutti i servizi» ----------

/** Valore di RingConfig.provider per «il più critico fra tutti i servizi» (mod. 63). */
const val RING_ANY = "*"

/** Finestra del 2×2 in modalità «il più critico»: la più critica fra tutti i servizi (Critical.kt), o null. */
fun ringPickAny(windows: List<UsageWindow>, now: Instant): UsageWindow? = mostCritical(windows, now)

/**
 * Riga sotto l'anello in modalità «il più critico»: il servizio e quando arriva il reset, perché la finestra
 * può cambiare servizio da un controllo all'altro. Es. «Claude\nreset tra 3h20», «Claude · esaurita\nven 09:00».
 */
fun ringSubAny(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
    val name = PROVIDER_NAMES[w.provider] ?: w.provider
    val reason = criticalReason(w, now)
    return if (reason != null) "$name · ${shortReason(reason)}\n${compactWhen(w.resetsAt, now, zone) ?: ""}".trim()
    else "$name\n${compactReset(w.resetsAt, now, zone)}"
}
