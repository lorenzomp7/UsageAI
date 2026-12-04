package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant

/*
 * Mod. 8: stato dei servizi (logica pura, niente Android). È la stessa di windows/usageai/stato.py.
 *
 * Fonti (documentazione di CodexBar, docs/status.md):
 * - Statuspage.io, api/v2/status.json: {"status":{"indicator":"none|minor|major|critical","description":"…"}};
 *   «maintenance» vale come un problema lieve, un valore sconosciuto come UNKNOWN.
 * - Gemini: feed degli incidenti di Google Workspace (incidents.json), un array di incidenti con begin, end,
 *   external_desc, status_impact, severity, service_name e affected_products[{title,id}].
 * Lo stato si legge senza credenziali ed è indipendente dai controlli dei consumi.
 */

enum class StatusLevel { NONE, MINOR, MAJOR, UNKNOWN }

data class StatusSource(val provider: String, val apiUrl: String, val pageUrl: String, val google: Boolean = false)

/** Prodotto «Gemini» nel feed degli incidenti di Google Workspace. */
const val GEMINI_PRODUCT_ID = "npdyhgECDJ6tB66MxXyo"

val STATUS_SOURCES: List<StatusSource> = listOf(
    StatusSource("claude", "https://status.claude.com/api/v2/status.json", "https://status.claude.com"),
    StatusSource("codex", "https://status.openai.com/api/v2/status.json", "https://status.openai.com"),
    StatusSource("cursor", "https://status.cursor.com/api/v2/status.json", "https://status.cursor.com"),
    StatusSource("copilot", "https://www.githubstatus.com/api/v2/status.json", "https://www.githubstatus.com"),
    StatusSource("gemini", "https://www.google.com/appsstatus/dashboard/incidents.json",
        "https://www.google.com/appsstatus/dashboard/", google = true),
)

/** Stato salvato di un servizio. [since]: da quando c'è il problema (null se tutto va bene). Tempi in ms. */
data class ServiceStatus(val level: StatusLevel, val text: String, val page: String, val checkedAt: Long, val since: Long?)

/** Risposta di Statuspage.io: (livello, descrizione). Un JSON non leggibile lancia [ApiException]. */
fun parseStatuspage(json: String): Pair<StatusLevel, String> {
    val root = try { Json.parseToJsonElement(json.trim()) } catch (e: Exception) {
        throw ApiException("Pagina di stato non leggibile.")
    }
    val status = (root as? JsonObject)?.get("status") as? JsonObject
        ?: throw ApiException("Pagina di stato non leggibile.")
    fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    val level = when (str(status["indicator"])?.trim()?.lowercase()) {
        "none" -> StatusLevel.NONE
        "minor", "maintenance" -> StatusLevel.MINOR
        "major", "critical" -> StatusLevel.MAJOR
        else -> StatusLevel.UNKNOWN
    }
    return level to (str(status["description"])?.trim() ?: "")
}

/**
 * Feed degli incidenti di Google: l'incidente attivo più grave che riguarda Gemini.
 * Attivo: «end» assente, vuoto o nel futuro. Gemini: id del prodotto, titolo o service_name «Gemini».
 * SERVICE_OUTAGE o severity «high» → MAJOR, altrimenti MINOR. Testo: prima riga di external_desc (max 120 caratteri).
 */
fun parseGoogleIncidents(json: String, now: Instant): Pair<StatusLevel, String> {
    val root = try { Json.parseToJsonElement(json.trim()) } catch (e: Exception) {
        throw ApiException("Feed degli incidenti di Google non leggibile.")
    }
    val incidents = root as? JsonArray ?: throw ApiException("Feed degli incidenti di Google non leggibile.")
    fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    var best: Pair<StatusLevel, String>? = null
    for (item in incidents) {
        val o = item as? JsonObject ?: continue
        val end = str(o["end"])
        if (!end.isNullOrBlank()) {
            val at = parseInstant(end)
            if (at == null || !at.isAfter(now)) continue
        }
        val products = (o["affected_products"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val gemini = products.any { str(it["id"]) == GEMINI_PRODUCT_ID || str(it["title"])?.trim() == "Gemini" } ||
            str(o["service_name"])?.trim() == "Gemini"
        if (!gemini) continue
        val major = str(o["status_impact"]) == "SERVICE_OUTAGE" || str(o["severity"])?.lowercase() == "high"
        val level = if (major) StatusLevel.MAJOR else StatusLevel.MINOR
        val text = (str(o["external_desc"]) ?: "").trim().lineSequence().firstOrNull { it.isNotBlank() }?.trim()
            ?.let { if (it.length > 120) it.take(119).trimEnd() + "…" else it } ?: ""
        if (best == null || (level == StatusLevel.MAJOR && best.first != StatusLevel.MAJOR)) best = level to text
    }
    return best ?: (StatusLevel.NONE to "")
}

/** Stato dopo una lettura riuscita: [ServiceStatus.since] resta finché il livello non torna NONE. */
fun nextStatus(old: ServiceStatus?, level: StatusLevel, text: String, page: String, now: Instant): ServiceStatus {
    val since = if (level == StatusLevel.NONE) null else old?.since ?: now.toEpochMilli()
    return ServiceStatus(level, text, page, now.toEpochMilli(), since)
}

/** Uno stato letto più di 60 minuti fa non vale più: diventa UNKNOWN (niente pallino). */
fun staleStatus(s: ServiceStatus, now: Instant): ServiceStatus =
    if (now.toEpochMilli() - s.checkedAt > Duration.ofMinutes(60).toMillis()) s.copy(level = StatusLevel.UNKNOWN) else s

/** Notifica solo quando inizia un disservizio grave. */
fun shouldAlertStatus(old: ServiceStatus?, new: ServiceStatus): Boolean =
    new.level == StatusLevel.MAJOR && old?.level != StatusLevel.MAJOR

/**
 * Lettura riuscita: (stato nuovo, notificare?). Il confronto usa il livello salvato senza scadenza: dopo più di
 * 60 minuti senza controlli (Doze) lo stesso disservizio non si notifica di nuovo. [ServiceStatus.since] resta.
 */
fun applyStatusRead(saved: ServiceStatus?, level: StatusLevel, text: String, page: String, now: Instant): Pair<ServiceStatus, Boolean> {
    val next = nextStatus(saved, level, text, page, now)
    return next to shouldAlertStatus(saved, next)
}

/** Pallini e righe cambiano (livello, testo o pagina, con la scadenza dei 60 minuti); l'ora della lettura non conta. */
fun statusesVisiblyChanged(old: Map<String, ServiceStatus>, new: Map<String, ServiceStatus>, now: Instant): Boolean {
    fun visible(m: Map<String, ServiceStatus>) = m.mapValues { (_, s) -> staleStatus(s, now).let { Triple(it.level, it.text, it.page) } }
    return visible(old) != visible(new)
}

/** Riga da mostrare sotto il servizio; null se va tutto bene o lo stato non è noto. */
fun statusLine(s: ServiceStatus?): String? {
    val head = when (s?.level) {
        StatusLevel.MINOR -> "● Problemi lievi in corso"
        StatusLevel.MAJOR -> "● Disservizio in corso"
        else -> return null
    }
    return if (s.text.isBlank()) head else "$head: ${s.text}"
}

/** Colore del pallino: giallo per i problemi lievi, rosso per i disservizi. */
fun statusColor(level: StatusLevel): Int? = when (level) {
    StatusLevel.MINOR -> 0xFFE6B800.toInt()
    StatusLevel.MAJOR -> 0xFFD2322D.toInt()
    else -> null
}

/** Il feed di Google pesa circa 280 KB: si legge al massimo ogni 30 minuti. */
fun googleDue(lastFetchMs: Long, now: Instant): Boolean =
    lastFetchMs <= 0 || now.toEpochMilli() - lastFetchMs >= Duration.ofMinutes(30).toMillis()

fun statusesToJson(m: Map<String, ServiceStatus>): String = buildJsonObject {
    for ((provider, s) in m) {
        put(provider, buildJsonObject {
            put("level", s.level.name)
            put("text", s.text)
            put("page", s.page)
            put("checked_at", s.checkedAt)
            s.since?.let { put("since", it) }
        })
    }
}.toString()

/** Lettura tollerante: le voci rotte si saltano. */
fun statusesFromJson(s: String?): Map<String, ServiceStatus> {
    if (s.isNullOrBlank()) return emptyMap()
    val root = runCatching { Json.parseToJsonElement(s) as? JsonObject }.getOrNull() ?: return emptyMap()
    fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    val out = linkedMapOf<String, ServiceStatus>()
    for ((provider, v) in root) {
        val o = v as? JsonObject ?: continue
        val level = StatusLevel.values().firstOrNull { it.name == str(o["level"]) } ?: continue
        val checked = (o["checked_at"] as? JsonPrimitive)?.longOrNull ?: continue
        out[provider] = ServiceStatus(level, str(o["text"]) ?: "", str(o["page"]) ?: "", checked,
            (o["since"] as? JsonPrimitive)?.longOrNull)
    }
    return out
}

// ---------- rev. 6 (A6): disservizi gravi e ore di silenzio ----------

/** Esito di una lettura di stato: notificare adesso ([post]) e i servizi con un disservizio in attesa. */
data class StatusAlertRoute(val post: Boolean, val pending: Set<String>)

/**
 * Nel silenzio il disservizio aspetta; dopo, arriva solo se è ancora grave (chi si sveglia vuole sapere se c'è
 * ancora; uno già finito non serve). [notify] è l'esito di [applyStatusRead] (disservizio grave appena iniziato).
 */
fun statusAlertAfterQuiet(provider: String, notify: Boolean, level: StatusLevel, quiet: Boolean, pending: Set<String>): StatusAlertRoute =
    if (quiet) StatusAlertRoute(false, when {
        notify -> pending + provider
        level != StatusLevel.MAJOR -> pending - provider
        else -> pending
    })
    else StatusAlertRoute(notify || (provider in pending && level == StatusLevel.MAJOR), pending - provider)

// ---------- rev. 6 (A7): servizi con lo stato da leggere ----------

/**
 * Servizi accesi con la credenziale propria **o** quella di un loro account in più ([accounts]: id «claude:@2»).
 * [has] non decifra niente (Store.hasCredential): va bene anche sul thread principale.
 */
fun statusActiveIds(services: List<String>, accounts: List<String>, enabled: (String) -> Boolean, has: (String) -> Boolean): Set<String> =
    services.filter { s -> enabled(s) && (has(s) || accounts.any { accountBase(it) == s && has(it) }) }.toSet()
