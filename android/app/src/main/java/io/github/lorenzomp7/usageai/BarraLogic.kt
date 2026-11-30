package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Logica pura della notifica fissa (mod. 25), delle percentuali nella barra di stato (mod. 39) e
 * dell'integrazione con Tasker e Automate (mod. 28). Niente Android: si prova con JUnit (BarraTaskerTest).
 * «La finestra più critica» arriva solo da Critical.kt.
 */

// ---------- mod. 25: notifica fissa con barra (Live Update su Android 16) ----------

/**
 * Finestra da mostrare nella notifica fissa: solo sessioni brevi (non periodi lunghi), non informative,
 * arrivate alla [threshold] e con il reset ancora nel futuro. Fra più candidate, la più critica.
 */
fun livePick(windows: List<UsageWindow>, threshold: Int, now: Instant): UsageWindow? {
    val candidates = windows.filter { w ->
        val reset: Instant? = w.resetsAt
        !w.isLong && !w.isInfo && w.utilization >= threshold && reset != null && reset.isAfter(now)
    }
    return criticalFirst(candidates, now).firstOrNull()
}

/** Durata breve della sessione per il titolo: 5 h → «5 h», 30 min → «30 min»; senza durata «». */
fun sessionShort(length: Duration?): String {
    if (length == null || length.isZero || length.isNegative) return ""
    val minutes: Long = (length.seconds + 30) / 60
    return if (minutes < 60) "$minutes min" else "${(minutes / 60.0).roundToInt()} h"
}

/**
 * Titolo della notifica fissa: «Claude 5 h 82% · reset tra 1 h 05», «… · reset tra 45 min»,
 * «… · reset in corso». I minuti sono arrotondati per eccesso (mai «0 min»), come compactWhen.
 */
fun liveTitle(w: UsageWindow, now: Instant): String {
    val name: String = PROVIDER_NAMES[w.provider] ?: w.provider
    val head: String = listOf(name, sessionShort(w.length), pctLabel(w.utilization)).filter { it.isNotEmpty() }.joinToString(" ")
    val reset: Instant = w.resetsAt ?: return head
    val secs: Long = Duration.between(now, reset).seconds
    val tail: String = if (secs <= 0) "reset in corso" else {
        val total: Long = (secs + 59) / 60
        if (total < 60) "reset tra $total min" else "reset tra %d h %02d".format(total / 60, total % 60)
    }
    return "$head · $tail"
}

/** Testo della notifica fissa: «Claude · Sessione 5 ore · reset lun 15:00 (tra 1 h 5 min)». */
fun liveText(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
    "${w.fullLabel} · ${formatReset(w.resetsAt, now, zone)}"

/** Avanzamento della barra, da 0 a 100 (per difetto, come pctLabel: 99,6 non sembra esaurita). */
fun liveProgress(util: Double): Int {
    if (util.isNaN()) return 0
    return floor(util.coerceIn(0.0, 100.0)).toInt()
}

/** Millisecondi fino al reset (per setTimeoutAfter), o null se il reset manca o è già passato. */
fun liveTimeoutMs(w: UsageWindow, now: Instant): Long? {
    val reset: Instant = w.resetsAt ?: return null
    val ms: Long = Duration.between(now, reset).toMillis()
    return if (ms > 0) ms else null
}

// ---------- mod. 39: percentuali nella barra di stato ----------

/** Numero dell'icona: per difetto sotto 100 (99,6 → «99»), arrotondato da 100 in su, al massimo «999». */
fun pinText(util: Double): String {
    if (util.isNaN()) return "0"
    if (util >= 999.0) return "999"
    val v: Int = if (util >= 100.0) util.roundToInt() else floor(util).toInt().coerceAtLeast(0)
    return v.coerceAtMost(999).toString()
}

/** Servizi fissati → testo per le impostazioni («claude,codex»), già ripulito come in [decodePins]. */
fun encodePins(ids: List<String>): String = decodePins(ids.joinToString(",")).joinToString(",")

/**
 * Testo delle impostazioni → servizi fissati: solo chiavi di PROVIDER_NAMES, senza doppioni, al massimo 3
 * (le icone accanto all'orologio).
 */
fun decodePins(text: String?): List<String> =
    if (text.isNullOrBlank()) emptyList()
    else text.split(',').map { it.trim() }.filter { it in PROVIDER_NAMES.keys }.distinct().take(3)

/** Per ogni servizio fissato, nell'ordine scelto, la sua finestra più critica (null se non ha dati). */
fun pinPicks(pins: List<String>, windows: List<UsageWindow>, now: Instant): List<Pair<String, UsageWindow?>> =
    decodePins(pins.joinToString(",")).map { p -> p to mostCriticalOf(p, windows, now) }

// ---------- mod. 28: Tasker e Automate ----------

/** Condizione-plugin di Tasker: «[service] [finestra] oltre [threshold]%». */
data class TaskerCondition(val service: String, val windowKey: String /* "*" = la più critica */, val windowLabel: String, val threshold: Int) {
    companion object {
        /** Valore di [windowKey] per «la finestra più critica del servizio». */
        const val ANY = "*"
    }
}

/**
 * Condizione dai valori del bundle di Tasker. L'ingresso non è fidato (qualunque app può mandarlo): servizio fra
 * quelli noti, finestra «*» o una chiave di quel servizio, testi corti, soglia da 1 a 100. Altrimenti null.
 */
fun conditionFromValues(service: String?, windowKey: String?, windowLabel: String?, threshold: Int): TaskerCondition? {
    if (service == null || service !in PROVIDER_NAMES.keys) return null
    if (threshold !in 1..100) return null
    val key: String = windowKey?.trim().orEmpty().ifEmpty { TaskerCondition.ANY }
    val maxText = 120
    if (key.length > maxText || key.any { it.isISOControl() }) return null
    if (key != TaskerCondition.ANY && !key.startsWith("$service:")) return null
    val label: String = windowLabel.orEmpty().filterNot { it.isISOControl() }.trim().take(maxText)
    return TaskerCondition(service, key, if (key == TaskerCondition.ANY) "" else label, threshold)
}

/**
 * Descrizione breve mostrata da Tasker: «Claude 5 ore oltre 80%», «Claude settimana oltre 80%»,
 * «Claude (la più critica) oltre 80%». «Sessione 5 ore» perde «Sessione »; le altre etichette prendono
 * l'iniziale minuscola.
 */
fun conditionBlurb(c: TaskerCondition): String {
    val name: String = PROVIDER_NAMES[c.service] ?: c.service
    val what: String = when {
        c.windowKey == TaskerCondition.ANY -> "(la più critica)"
        c.windowLabel.startsWith("Sessione ") -> c.windowLabel.removePrefix("Sessione ")
        else -> c.windowLabel.replaceFirstChar { it.lowercaseChar() }
    }
    return listOf(name, what, "oltre ${c.threshold}%").filter { it.isNotEmpty() }.joinToString(" ")
}

/**
 * Vero se la finestra della condizione è arrivata alla soglia; falso se è sotto o se il suo reset è già passato
 * (il consumo è ripartito da zero); null se mancano i dati (servizio o finestra assenti).
 */
fun conditionSatisfied(c: TaskerCondition, windows: List<UsageWindow>, now: Instant): Boolean? {
    val mine: List<UsageWindow> = windows.filter { it.provider == c.service && !it.isInfo }
    val w: UsageWindow = (if (c.windowKey == TaskerCondition.ANY) mostCritical(mine, now)
    else mine.firstOrNull { it.key == c.windowKey }) ?: return null
    val reset: Instant? = w.resetsAt
    if (reset != null && !reset.isAfter(now)) return false
    return w.utilization >= c.threshold
}

/**
 * Extra del broadcast io.github.lorenzomp7.usageai.UPDATE, tutti come testo: service, service_name, window,
 * window_label, percent (intero, come pctLabel), resets_at (ISO 8601 in UTC o «»), resets_in_min (minuti
 * per eccesso, 0 se il reset è passato, «» se manca). Nessuna credenziale.
 */
fun taskerExtras(w: UsageWindow, now: Instant): List<Pair<String, String>> {
    val reset: Instant? = w.resetsAt
    val minutes: String = if (reset == null) "" else {
        val secs: Long = Duration.between(now, reset).seconds
        if (secs <= 0) "0" else ((secs + 59) / 60).toString()
    }
    return listOf(
        "service" to w.provider,
        "service_name" to (PROVIDER_NAMES[w.provider] ?: w.provider),
        "window" to w.key,
        "window_label" to w.label,
        "percent" to pctLabel(w.utilization).removeSuffix("%"),
        "resets_at" to (reset?.toString() ?: ""),
        "resets_in_min" to minutes,
    )
}
