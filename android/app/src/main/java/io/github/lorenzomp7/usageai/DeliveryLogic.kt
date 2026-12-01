package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId

/*
 * Consegna degli avvisi: ore di silenzio (mod. 38), gruppi per servizio e «Silenzia fino al reset» (mod. 26).
 * Logica pura, niente Android: la usa AlertDelivery.kt. Le ore di silenzio sono le stesse dell'app Windows
 * (windows/usageai/quiet.py); gruppi e pulsanti ci sono solo su Android.
 */

/** Ore di silenzio in ora locale, per esempio dalle 23 alle 7. Spente di default. */
data class QuietHours(val enabled: Boolean = false, val startHour: Int = 23, val endHour: Int = 7)

/**
 * true se [now] cade nelle ore di silenzio: con inizio prima della fine vale [inizio, fine), altrimenti
 * il silenzio passa la mezzanotte (ora ≥ inizio oppure ora < fine). Inizio uguale alla fine o spento: false.
 */
fun isQuiet(now: Instant, q: QuietHours, zone: ZoneId = ZoneId.systemDefault()): Boolean {
    if (!q.enabled || q.startHour == q.endHour) return false
    val h: Int = now.atZone(zone).hour
    return if (q.startHour < q.endHour) h >= q.startHour && h < q.endHour
    else h >= q.startHour || h < q.endHour
}

/**
 * Avviso tenuto da parte durante le ore di silenzio; [at] in millisecondi. [windowKey], [resetsAt] ed [expiresAt]
 * (ISO) sono la finestra dell'avviso, il suo reset e la scadenza dei crediti (mod. 52) quando è entrato in coda:
 * alla fine del silenzio l'avviso si scarta se quel reset è passato, se i crediti sono già scaduti o se la
 * finestra è stata silenziata.
 */
data class QueuedAlert(
    val key: String,
    val title: String,
    val text: String,
    val at: Long,
    val windowKey: String? = null,
    val resetsAt: String? = null,
    val expiresAt: String? = null,
)

/** Da pubblicare subito, coda da salvare e avvisi usciti dalla coda (per il riassunto). */
data class Routed(val post: List<Alert>, val queue: List<QueuedAlert>, val flushed: List<QueuedAlert>)

/**
 * Nelle ore di silenzio passano solo gli avvisi critici; gli altri vanno in coda (stessa chiave: vince
 * l'ultimo). Fuori dal silenzio passano tutti e la coda si svuota in [Routed.flushed].
 * Gli elementi in coda da più di 24 ore si scartano.
 */
fun routeAlerts(
    alerts: List<Alert>,
    queue: List<QueuedAlert>,
    now: Instant,
    q: QuietHours,
    zone: ZoneId = ZoneId.systemDefault(),
    windows: List<UsageWindow> = emptyList(),
): Routed {
    val nowMs: Long = now.toEpochMilli()
    val maxAgeMs: Long = 24L * 3600 * 1000
    val kept: List<QueuedAlert> = queue.filter { nowMs - it.at <= maxAgeMs }
    if (!isQuiet(now, q, zone)) return Routed(alerts, emptyList(), kept)
    val keys: List<String> = windows.map { it.key }
    var next: List<QueuedAlert> = kept
    for (a in alerts) {
        if (a.critical) continue
        val wk: String? = windowKeyOf(a.key, keys)
        val w: UsageWindow? = windows.firstOrNull { it.key == wk }
        next = next.filter { it.key != a.key } +
            QueuedAlert(a.key, a.title, a.text, nowMs, wk, w?.resetsAt?.toString(), w?.expiresAt?.toString())
    }
    return Routed(alerts.filter { it.critical }, next, emptyList())
}

/**
 * Gli avvisi usciti dalla coda che valgono ancora: si scartano quelli il cui reset è già passato (la finestra
 * è cambiata, l'avviso non è più vero), i crediti in scadenza già scaduti (mod. 52) e quelli di una finestra
 * silenziata con «Silenzia fino al reset».
 */
fun freshQueued(items: List<QueuedAlert>, muted: Map<String, String>, now: Instant): List<QueuedAlert> =
    items.filter { e ->
        val reset: Instant? = parseInstant(e.resetsAt)
        val passed: Boolean = reset != null && !reset.isAfter(now)
        val expired: Boolean = parseInstant(e.expiresAt)?.let { !it.isAfter(now) } ?: false
        val silenced: Boolean = e.windowKey != null && (muted[e.windowKey]?.let { sameWindow(it, reset) } ?: false)
        !passed && !expired && !silenced
    }

/** Titolo e testo del riassunto di fine silenzio, o null se la coda era vuota. */
fun quietSummary(items: List<QueuedAlert>): Pair<String, String>? {
    if (items.isEmpty()) return null
    val n: Int = items.size
    val title: String = if (n == 1) "UsageAI: 1 avviso durante le ore di silenzio"
    else "UsageAI: $n avvisi durante le ore di silenzio"
    val lines: MutableList<String> = items.take(5).map { it.title }.toMutableList()
    if (n > 5) lines += "…e altri ${n - 5}"
    return title to lines.joinToString("\n")
}

fun queueToJson(q: List<QueuedAlert>): String = buildJsonArray {
    for (e in q) {
        add(buildJsonObject {
            put("key", e.key)
            put("title", e.title)
            put("text", e.text)
            put("at", e.at)
            put("window", e.windowKey)
            put("resets_at", e.resetsAt)
            put("expires_at", e.expiresAt)
        })
    }
}.toString()

fun queueFromJson(s: String?): List<QueuedAlert> {
    if (s.isNullOrBlank()) return emptyList()
    val arr = runCatching { Json.parseToJsonElement(s) as? JsonArray }.getOrNull() ?: return emptyList()
    return arr.mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        QueuedAlert(
            key = (o["key"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null,
            title = (o["title"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null,
            text = (o["text"] as? JsonPrimitive)?.contentOrNull ?: "",
            at = (o["at"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null,
            windowKey = (o["window"] as? JsonPrimitive)?.contentOrNull,
            resetsAt = (o["resets_at"] as? JsonPrimitive)?.contentOrNull,
            expiresAt = (o["expires_at"] as? JsonPrimitive)?.contentOrNull,
        )
    }
}

// ---------- gruppi e silenzio per finestra (mod. 26, solo Android) ----------

/** "claude:five_hour:pace" -> "claude". */
fun providerOf(alertKey: String): String = alertKey.substringBefore(':')

/** Un gruppo di notifiche per servizio. */
fun groupKeyOf(alertKey: String): String = "usageai." + providerOf(alertKey)

/**
 * Canale di un avviso: «unused» (senza suono) per la quota non usata, «info» (senza suono, D10) per «molto spazio»
 * (mod. 58) e il riepilogo del lunedì (mod. 44), «alerts» per gli altri.
 */
fun alertChannelOf(alertKey: String): String = when {
    alertKey.endsWith(":unused") -> "unused"
    alertKey.endsWith(":spazio") || alertKey.endsWith(":riepilogo") -> "info"
    else -> "alerts"
}

/**
 * Canale della notifica riassuntiva del gruppo: senza suono solo se lo sono tutti i figli («info» se ce n'è almeno
 * uno, se no «unused»), altrimenti «alerts».
 */
fun groupChannelOf(childChannels: Collection<String>): String = when {
    childChannels.isEmpty() || childChannels.any { it != "unused" && it != "info" } -> "alerts"
    childChannels.any { it == "info" } -> "info"
    else -> "unused"
}

/** La finestra a cui appartiene l'avviso: la chiave più lunga uguale alla chiave dell'avviso o suo prefisso. */
fun windowKeyOf(alertKey: String, windowKeys: Collection<String>): String? =
    windowKeys.filter { alertKey == it || alertKey.startsWith("$it:") }.maxByOrNull { it.length }

/** «Silenzia fino al reset» ha senso solo con un'ora di reset nota, e non sull'avviso di reset stesso. */
fun canMute(alertKey: String, w: UsageWindow?): Boolean = w?.resetsAt != null && !alertKey.endsWith(":reset")

/** Silenzia la finestra [windowKey] fino al reset [resetsAtIso]. */
fun muteWindow(muted: Map<String, String>, windowKey: String, resetsAtIso: String): Map<String, String> =
    muted + (windowKey to resetsAtIso)

/** true se la finestra è silenziata e il silenzio vale ancora (stessa finestra, stesso reset). */
fun isMuted(muted: Map<String, String>, w: UsageWindow): Boolean =
    muted[w.key]?.let { sameWindow(it, w.resetsAt) } ?: false

/** Toglie i silenzi scaduti: reset passato, oppure la finestra attuale ha un altro reset (finestra nuova). */
fun cleanMuted(muted: Map<String, String>, windows: List<UsageWindow>, now: Instant): Map<String, String> =
    muted.filter { (k, v) ->
        val at: Instant? = parseInstant(v)
        if (at == null || !at.isAfter(now)) {
            false
        } else {
            val w: UsageWindow? = windows.firstOrNull { it.key == k }
            w == null || sameWindow(v, w.resetsAt)
        }
    }

/** Toglie gli avvisi delle finestre silenziate; gli altri restano. */
fun filterMuted(alerts: List<Alert>, muted: Map<String, String>, windows: List<UsageWindow>): List<Alert> {
    if (muted.isEmpty()) return alerts
    val keys: List<String> = windows.map { it.key }
    return alerts.filter { a ->
        val k: String? = windowKeyOf(a.key, keys)
        val w: UsageWindow? = if (k == null) null else windows.firstOrNull { it.key == k }
        w == null || !isMuted(muted, w)
    }
}
