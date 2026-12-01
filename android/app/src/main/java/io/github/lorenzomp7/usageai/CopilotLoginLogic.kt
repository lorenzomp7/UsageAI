package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/*
 * Mod. 11: accesso a Copilot con il codice di GitHub (device flow), logica pura. Come windows/usageai/copilot_login.py.
 *
 * Passi (documentazione GitHub «Authorizing OAuth apps → Device flow» e CodexBar docs/copilot.md):
 * POST github.com/login/device/code (client_id, scope=read:user) → device_code, user_code, verification_uri,
 * expires_in, interval; poi POST github.com/login/oauth/access_token (client_id, device_code, grant_type) finché
 * arriva access_token. GitHub risponde 200 anche con un errore: prima si guarda «error», poi «access_token».
 */

/**
 * client_id dell'OAuth App «UsageAI» su GitHub (device flow attivo). Non è segreto. Se fosse vuoto, il pulsante
 * «Accedi con GitHub» non comparirebbe e resterebbe solo il token incollato.
 */
const val COPILOT_CLIENT_ID = "Ov23ct4SAz6ANexXR76Q"   // client_id dell'OAuth App «UsageAI» su GitHub (device flow attivo)

data class GithubDeviceCode(val deviceCode: String, val userCode: String, val verificationUri: String, val interval: Long, val expiresIn: Long)

sealed class GithubPoll {
    object Pending : GithubPoll()
    object SlowDown : GithubPoll()
    data class Token(val token: String) : GithubPoll()
    data class Failed(val message: String) : GithubPoll()
}

/**
 * Codice HTTP che basta da solo: 429, 5xx o un 4xx senza JSON (pagina d'errore) → «Accesso a GitHub non riuscito
 * (HTTP N).»; null se la risposta va letta (GitHub manda i suoi errori in JSON, anche con 200).
 */
fun githubHttpError(status: Int, body: String): String? {
    val json = runCatching { Json.parseToJsonElement(body.trim()) as? JsonObject }.getOrNull() != null
    return if (status == 429 || status >= 500 || (status in 400..499 && !json)) "Accesso a GitHub non riuscito (HTTP $status)." else null
}

/** Risposta di /login/device/code. Un errore o un dato non sicuro lancia [ApiException] con un testo per l'utente. */
fun githubDeviceCode(json: String): GithubDeviceCode {
    val o = runCatching { Json.parseToJsonElement(json.trim()) as? JsonObject }.getOrNull()
        ?: throw ApiException("Risposta di GitHub non leggibile.")
    fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.contentOrNull
    fun num(e: JsonElement?): Long? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
        ?.takeIf { it.isFinite() }?.toLong()
    if (str(o["error"]) != null) {
        val p = githubPoll(json)
        throw ApiException((p as? GithubPoll.Failed)?.message ?: "Accesso a GitHub non riuscito.")
    }
    val device = str(o["device_code"])?.takeIf { it.isNotBlank() } ?: throw ApiException("GitHub non ha dato un codice.")
    val user = str(o["user_code"])?.takeIf { it.isNotBlank() } ?: throw ApiException("GitHub non ha dato un codice.")
    if (!user.all { it in 'A'..'Z' || it in '0'..'9' || it == '-' }) throw ApiException("Codice di GitHub non valido.")
    val uri = str(o["verification_uri"]) ?: throw ApiException("GitHub non ha dato l'indirizzo di accesso.")
    if (!uri.startsWith("https://github.com/")) throw ApiException("Indirizzo di accesso di GitHub non sicuro.")
    return GithubDeviceCode(device, user, uri, (num(o["interval"]) ?: 5L).coerceIn(1L, 30L),
        (num(o["expires_in"])?.takeIf { it <= EPOCH_MAX_SECONDS } ?: 900L).coerceAtLeast(60L))   // enorme: come assente
}

/** Risposta di /login/oauth/access_token durante l'attesa. */
fun githubPoll(json: String): GithubPoll {
    val o = runCatching { Json.parseToJsonElement(json.trim()) as? JsonObject }.getOrNull()
        ?: return GithubPoll.Failed("Risposta di GitHub non leggibile.")
    fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.contentOrNull
    val error = str(o["error"])
    if (error != null) return when (error) {
        "authorization_pending" -> GithubPoll.Pending
        "slow_down" -> GithubPoll.SlowDown
        "expired_token", "token_expired" -> GithubPoll.Failed("Il codice è scaduto: riprova.")
        "access_denied" -> GithubPoll.Failed("Accesso negato su GitHub.")
        "device_flow_disabled" -> GithubPoll.Failed("L'accesso con codice non è attivo per l'app UsageAI su GitHub.")
        "incorrect_client_credentials" -> GithubPoll.Failed("Identificativo dell'app GitHub non valido: aggiorna UsageAI.")
        else -> GithubPoll.Failed(if (error.length <= 40 && error.all { it in 'a'..'z' || it == '_' })
            "Accesso a GitHub non riuscito ($error)." else "Accesso a GitHub non riuscito.")
    }
    val token = str(o["access_token"]) ?: return GithubPoll.Failed("Risposta di GitHub non leggibile.")
    // Il token finisce in un'intestazione HTTP: solo caratteri sicuri.
    val safe = token.isNotEmpty() && token.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_-." }
    if (!safe) return GithubPoll.Failed("Risposta di GitHub non leggibile.")
    return GithubPoll.Token(token)
}
