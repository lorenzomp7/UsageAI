package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.time.ZoneId

/*
 * Scadenza dei reset dei limiti di Codex (mod. 46): logica pura, senza Android. Su Windows la stessa lettura è
 * in windows/usageai/providers/codex.py (reset_first_expiry).
 *
 * Risposta di GET chatgpt.com/backend-api/wham/rate-limit-reset-credits (forma da CodexBar, MIT:
 * CodexOAuthUsageFetcher.swift e il test CodexRateLimitResetCreditsTests.swift):
 * {"credits":[{"id","reset_type","status","granted_at","expires_at",…}], "available_count": N}.
 * UsageAI legge soltanto: non riscatta mai un reset.
 */

/**
 * La prima scadenza fra i reset «available» con `expires_at` nel futuro; null se non ce ne sono, se la risposta
 * non è leggibile o se `available_count` è negativo (risposta non valida).
 */
fun codexResetFirstExpiry(json: String, now: Instant): Instant? {
    val root = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
    val count: Double? = (root["available_count"] as? JsonPrimitive)?.doubleOrNull
    if (count != null && count < 0) return null
    val credits = root["credits"] as? JsonArray ?: return null
    return credits.mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val status: String? = (o["status"] as? JsonPrimitive)?.contentOrNull
        if (status != "available") return@mapNotNull null
        parseInstant((o["expires_at"] as? JsonPrimitive)?.contentOrNull)?.takeIf { it.isAfter(now) }
    }.minOrNull()
}

/**
 * Riscrive solo la riga «codex:resets»: nota «1 (il primo scade il 12/12)» (come su Windows) e [UsageWindow.expiresAt],
 * così la riga entra nell'avviso dei crediti in scadenza (mod. 52). Senza scadenza le finestre restano come sono.
 */
fun withCodexResetExpiry(windows: List<UsageWindow>, expiry: Instant?, zone: ZoneId = ZoneId.systemDefault()): List<UsageWindow> {
    if (expiry == null) return windows
    val t = expiry.atZone(zone)
    return windows.map { w ->
        if (w.key != "codex:resets") return@map w
        val count: String = w.note?.trim()?.takeWhile { it.isDigit() }?.takeIf { it.isNotEmpty() } ?: return@map w
        w.copy(note = "$count (il primo scade il %02d/%02d)".format(t.dayOfMonth, t.monthValue), expiresAt = expiry)
    }
}
