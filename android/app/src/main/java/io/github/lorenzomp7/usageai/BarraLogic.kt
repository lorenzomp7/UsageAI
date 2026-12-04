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

/** Intervallo dei controlli periodici (UsageWorker: 15 minuti, il minimo concesso da Android). */
const val CHECK_INTERVAL_MS: Long = 15 * 60 * 1000L

/** Età massima di un'icona: senza un controllo che la aggiorni entro due intervalli, sparisce da sola. */
const val PIN_MAX_AGE_MS: Long = 2 * CHECK_INTERVAL_MS

/**
 * Millisecondi per setTimeoutAfter dell'icona: fino al reset della finestra mostrata (dopo il reset la % è
 * vecchia), ma mai oltre [capMs]; senza reset, o con il reset passato, [capMs].
 */
fun pinTimeoutMs(w: UsageWindow, now: Instant, capMs: Long = PIN_MAX_AGE_MS): Long =
    liveTimeoutMs(w, now)?.coerceAtMost(capMs) ?: capMs

/** Ultima icona pubblicata in una posizione: contenuto (numero, titolo, testo) e scadenza in ms dall'epoca. */
data class PinShown(val key: String, val deadlineMs: Long)

/** Contenuto di un'icona per il confronto con quella già pubblicata. */
fun pinKey(number: String, title: String, text: String): String = "$number\u0000$title\u0000$text"

/** Di quanto una nuova scadenza può allungare quella pubblicata senza ripubblicare l'icona. */
const val PIN_REPOST_SLACK_MS: Long = 5 * 60 * 1000L

/**
 * Vero se l'icona va ripubblicata: non è più attiva (scorsa via, scaduta, mai pubblicata), il contenuto è cambiato,
 * la nuova scadenza è prima di quella pubblicata (oltre 1 s di arrotondamento) o la allunga di più di [slackMs].
 * Così l'icona resta al massimo [PIN_MAX_AGE_MS] dall'ultima pubblicazione e almeno PIN_MAX_AGE_MS − [slackMs]
 * dall'ultimo controllo, senza ridisegnarla a ogni «Aggiorna ora» con gli stessi dati.
 */
fun pinNeedsRepost(prev: PinShown?, key: String, deadlineMs: Long, active: Boolean,
                   slackMs: Long = PIN_REPOST_SLACK_MS): Boolean =
    !active || prev == null || prev.key != key ||
        deadlineMs < prev.deadlineMs - 1000 || deadlineMs - prev.deadlineMs > slackMs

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

/** Per ogni servizio fissato, nell'ordine scelto, la finestra più critica del principale (null se non ha dati; rev. 6 A5). */
fun pinPicks(pins: List<String>, windows: List<UsageWindow>, now: Instant): List<Pair<String, UsageWindow?>> =
    decodePins(pins.joinToString(",")).map { p -> p to mostCriticalOfOwner(p, windows, now) }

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

/**
 * Limite alle risposte di TaskerQueryReceiver, che è esportato: qualunque app può chiedere la condizione.
 * La stessa condizione (servizio, finestra, soglia) si valuta al massimo una volta in [windowMs]: le richieste
 * ripetute nel frattempo ricevono la risposta già data. Per ogni servizio al massimo [perService] valutazioni
 * in [windowMs] (più condizioni di Tasker sullo stesso servizio, chieste insieme); oltre: null («sconosciuta»).
 * Al massimo [maxKeys] condizioni ricordate: le chiavi le sceglie chi chiede.
 */
class TaskerQueryLimiter(private val perService: Int = 8, private val windowMs: Long = 1000L, private val maxKeys: Int = 64) {
    private val answers = LinkedHashMap<String, Pair<Long, Int>>()   // condizione → (istante, risposta)
    private val counts = HashMap<String, Pair<Long, Int>>()           // servizio → (inizio finestra, valutazioni)

    private fun recent(t: Long, nowMs: Long): Boolean = nowMs >= t && nowMs - t < windowMs

    @Synchronized
    fun answer(c: TaskerCondition, nowMs: Long, evaluate: () -> Int): Int? {
        val key = "${c.service}\u0000${c.windowKey}\u0000${c.threshold}"
        answers[key]?.let { (t, code) -> if (recent(t, nowMs)) return code }
        val (start, n) = counts[c.service]?.takeIf { recent(it.first, nowMs) } ?: (nowMs to 0)
        if (n >= perService) return null
        counts[c.service] = start to n + 1
        val code: Int = evaluate()
        answers.remove(key)
        answers[key] = nowMs to code
        if (answers.size > maxKeys) {
            answers.entries.removeAll { !recent(it.value.first, nowMs) }
            while (answers.size > maxKeys) answers.remove(answers.keys.first())
        }
        return code
    }
}

/**
 * Riga del registro diagnostico per un errore di una superficie (notifica fissa, icone, Tasker): solo il nome della
 * superficie e la classe dell'eccezione, ripulita (mai il messaggio, che potrebbe contenere dati).
 */
fun surfaceErrorLine(at: Instant, surface: String, errorClass: String?, zone: ZoneId = ZoneId.systemDefault()): String {
    val cls: String = errorClass.orEmpty().filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '.' || it == '$' }
        .take(100).ifEmpty { "Errore" }
    val time: String = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").format(at.atZone(zone))
    return listOf(time, "usageai", "errore interno", "HTTP –", surface, cls).joinToString(" · ")
}

// ---------- mod. 64: barra a segmenti colorati (Android 16) ----------

private const val LIVE_GREEN = 0xFF43A047.toInt()
private const val LIVE_ORANGE = 0xFFE68C14.toInt()
private const val LIVE_RED = 0xFFE53935.toInt()

/**
 * Segmenti della barra della notifica fissa, come (lunghezza, colore) che sommano sempre 100: verde fino a
 * min(soglia, 90), arancione dalla soglia a 90 solo se la soglia è sotto 90, rosso da 90 a 100. I segmenti
 * vuoti si tolgono. La soglia si limita a 1..100 (come BarraPrefs.livePct).
 * Esempi: 80 → verde 80, arancione 10, rosso 10; 95 → verde 90, rosso 10; 1 → verde 1, arancione 89, rosso 10.
 */
fun liveSegments(threshold: Int): List<Pair<Int, Int>> {
    val t: Int = threshold.coerceIn(1, 100)
    val green: Int = minOf(t, 90)
    val orange: Int = 90 - green
    return listOf(Pair(green, LIVE_GREEN), Pair(orange, LIVE_ORANGE), Pair(10, LIVE_RED)).filter { it.first > 0 }
}

/**
 * Firma della notifica fissa: titolo, testo e avanzamento. Se non cambia (e la notifica è ancora attiva) la
 * notifica non si ripubblica.
 */
fun liveSignature(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
    "${liveTitle(w, now)}\u0000${liveText(w, now, zone)}\u0000${liveProgress(w.utilization)}"
