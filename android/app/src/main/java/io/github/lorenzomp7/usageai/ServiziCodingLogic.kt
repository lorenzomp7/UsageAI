package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Servizi per chi programma della quarta tornata (B1): OpenCode (mod. 16), Amp (mod. 17), Windsurf (mod. 18).
 * Logica pura, senza Android: gli indirizzi non sono documentati, sono quelli che usa CodexBar (MIT, commit
 * a26ca57). Le fixture costruite vanno confermate con una registrazione vera. È la stessa dell'app Windows:
 * windows/usageai/providers/{opencode,amp,windsurf}.py.
 */

// ---------------- Windsurf (mod. 18) ----------------

/** I 4 valori del localStorage di windsurf.com (o app.devin.ai) che servono a GetPlanStatus. */
data class WindsurfAuth(val session: String, val auth1: String, val account: String, val org: String)

/**
 * Sessione di Windsurf dal JSON incollato (o letto nella WebView): `devin_session_token`, `devin_auth1_token`,
 * `devin_account_id`, `devin_primary_org_id`, anche nelle varianti camelCase che accetta CodexBar
 * (WindsurfWebFetcher.swift, sessionAuth). Valori vuoti o mancanti → null. Il JSON può stare su più righe.
 */
fun windsurfAuth(credential: String): WindsurfAuth? {
    var text = credential.trim()
    if (text.length >= 2 && text.startsWith("'") && text.endsWith("'")) text = text.substring(1, text.length - 1).trim()
    val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
    fun pick(vararg keys: String): String? {
        for (k in keys) {
            val p = root[k] as? JsonPrimitive ?: continue
            if (p is JsonNull) continue
            val v = p.contentOrNull?.trim() ?: continue
            if (v.isNotEmpty()) return v
        }
        return null
    }
    return WindsurfAuth(
        session = pick("devin_session_token", "devinSessionToken", "sessionToken") ?: return null,
        auth1 = pick("devin_auth1_token", "devinAuth1Token", "auth1Token") ?: return null,
        account = pick("devin_account_id", "devinAccountId", "accountID", "accountId") ?: return null,
        org = pick("devin_primary_org_id", "devinPrimaryOrgId", "primaryOrgID", "primaryOrgId") ?: return null,
    )
}

/** Corpo di GetPlanStatus: campo 1 = token di sessione, campo 2 = 1 (anche lo stato delle ricariche). */
fun windsurfRequest(token: String): ByteArray = pbEncode(listOf(
    PbField(1, PbValue.Bytes(token.toByteArray(Charsets.UTF_8))),
    PbField(2, PbValue.Varint(1)),
))

/**
 * Risposta di GetPlanStatus (protobuf). Numeri dei campi da CodexBar (WindsurfPlanStatusProtoCodec, verificati
 * da CodexBar sul traffico vero il 17/04/2026): 1 = PlanStatus; dentro, 1 = PlanInfo (2 = nome del piano),
 * 3 = fine del piano (Timestamp, 1 = secondi), 14/15 = % giornaliera/settimanale **rimasta**, 17/18 = reset in
 * secondi Unix. Usato = 100 − rimasta. In protobuf 3 uno zero non viaggia: con il reset presente e la % assente
 * la quota rimasta è 0 (da confermare con una registrazione). Le durate (1 giorno, 7 giorni) non vengono da
 * Windsurf: da confermare. Riga informativa «Piano» con il nome e «fino al gg/mm».
 */
fun windsurfWindows(body: ByteArray, now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<UsageWindow> {
    val unreadable = "Risposta di Windsurf non leggibile."
    fun decode(b: ByteArray): List<PbField> = try {
        pbDecode(b)
    } catch (e: ApiException) {
        throw ApiException(unreadable, formatChanged = true)   // pbDecode parla di Grok: qui è Windsurf
    }
    fun bytesOf(fields: List<PbField>, n: Int): ByteArray? =
        (fields.lastOrNull { it.number == n && it.value is PbValue.Bytes }?.value as? PbValue.Bytes)?.b
    fun varintOf(fields: List<PbField>, n: Int): Long? =
        (fields.lastOrNull { it.number == n && it.value is PbValue.Varint }?.value as? PbValue.Varint)?.v
    fun epoch(v: Long?): Instant? = v?.takeIf { it in 1..32_503_680_000L }?.let { Instant.ofEpochSecond(it) }

    val status: List<PbField> = decode(bytesOf(decode(body), 1) ?: throw ApiException(unreadable, formatChanged = true))
    val out = mutableListOf<UsageWindow>()
    fun quota(pctField: Int, resetField: Int, key: String, label: String, length: Duration) {
        val reset: Instant? = epoch(varintOf(status, resetField))
        val remaining: Long = varintOf(status, pctField) ?: (if (reset != null) 0L else return)
        out += UsageWindow("windsurf", key, label, (100.0 - remaining).coerceIn(0.0, 100.0), reset, length)
    }
    quota(14, 17, "windsurf:day", "Giorno", Duration.ofDays(1))
    quota(15, 18, "windsurf:week", "Settimana", Duration.ofDays(7))

    val info: List<PbField>? = bytesOf(status, 1)?.let { runCatching { pbDecode(it) }.getOrNull() }
    val plan: String? = info?.let { bytesOf(it, 2) }?.toString(Charsets.UTF_8)?.trim()?.takeIf { it.isNotEmpty() }
    val end: Instant? = bytesOf(status, 3)?.let { runCatching { pbDecode(it) }.getOrNull() }?.let { epoch(varintOf(it, 1)) }
    val until: String? = end?.let { "fino al " + DateTimeFormatter.ofPattern("dd/MM").format(it.atZone(zone)) }
    val note: String? = listOfNotNull(plan, until).joinToString(" · ").takeIf { it.isNotEmpty() }
    if (note != null) out += UsageWindow("windsurf", "windsurf:plan", "Piano", 0.0, null, null, note = note)
    if (out.isEmpty()) throw ApiException(unreadable, formatChanged = true)
    return out
}
