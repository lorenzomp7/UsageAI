package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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

// ---------------- OpenCode (mod. 16) ----------------

/**
 * Credenziale di OpenCode (D4): un header Cookie (con «=») va alla console, una chiave API di OpenCode Go
 * (senza «=») all'API. «Cookie:» davanti è accettato.
 */
fun openCodeIsCookie(credential: String): Boolean {
    var c = credential.trim()
    if (c.lowercase().startsWith("cookie:")) c = c.substring(7).trim()
    return '=' in c
}

/**
 * API di OpenCode Go con la chiave: GET opencode.ai/zen/go/v1/usage → `usage.rolling` (5 ore), `usage.weekly` e
 * `usage.monthly` (facoltative), `renewAt`. In ogni finestra la % (già 0-100) da una delle chiavi di CodexBar
 * (OpenCodeWebParsing.swift: usagePercent, usedPercent, percent…) o da used/limit; il reset da resetInSec… (secondi
 * da adesso) oppure da resetAt… (secondi, millisecondi o ISO). Il mese senza reset usa renewAt. Senza `rolling`
 * la risposta è cambiata. Indirizzo non documentato, lo stesso di CodexBar (OpenCodeGoUsageFetcher.swift).
 */
fun openCodeUsage(json: String, now: Instant): List<UsageWindow> {
    val changed = "Risposta di OpenCode cambiata."
    val text = json.trim()
    if (text.startsWith("<")) throw ApiException("OpenCode ha risposto con una pagina web invece che con i dati " +
        "(probabile blocco o accesso scaduto).")
    val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject
        ?: throw ApiException(changed, formatChanged = true)
    val usage = root["usage"] as? JsonObject ?: throw ApiException(changed, formatChanged = true)
    fun num(e: JsonElement?): Double? =
        (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
    fun date(e: JsonElement?): Instant? {
        val p = e as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        val n = num(p)
        if (n != null) return when {
            n > 1e12 -> Instant.ofEpochMilli(n.toLong())
            n > 1e9 -> Instant.ofEpochMilli((n * 1000).toLong())
            else -> null
        }
        return parseInstant(p.contentOrNull)
    }
    val percentKeys = listOf("usagePercent", "usedPercent", "percentUsed", "percent", "usage_percent", "used_percent",
        "utilization", "utilizationPercent", "utilization_percent", "usage")
    val resetInKeys = listOf("resetInSec", "resetInSeconds", "resetSeconds", "reset_sec", "reset_in_sec",
        "resetsInSec", "resetsInSeconds", "resetIn", "resetSec")
    val resetAtKeys = listOf("resetAt", "resetsAt", "reset_at", "resets_at", "nextReset", "next_reset", "renewAt", "renew_at")
    val renewAt: Instant? = listOf(usage, root).firstNotNullOfOrNull { o -> listOf("renewAt", "renew_at").firstNotNullOfOrNull { date(o[it]) } }
    fun window(o: JsonObject?, key: String, fallbackReset: Instant?, length: (Instant?) -> Duration): UsageWindow? {
        if (o == null) return null
        var pct: Double? = percentKeys.firstNotNullOfOrNull { num(o[it]) }
        if (pct == null) {
            val used = listOf("used", "usage", "consumed", "count", "usedTokens").firstNotNullOfOrNull { num(o[it]) }
            val limit = listOf("limit", "total", "quota", "max", "cap", "tokenLimit").firstNotNullOfOrNull { num(o[it]) }
            if (used != null && limit != null && limit > 0) pct = used / limit * 100
        }
        if (pct == null) return null
        val reset: Instant? = resetInKeys.firstNotNullOfOrNull { num(o[it]) }?.takeIf { it > 0 }?.let { now.plusSeconds(it.toLong()) }
            ?: resetAtKeys.firstNotNullOfOrNull { date(o[it]) } ?: fallbackReset
        val len = length(reset)
        return UsageWindow("opencode", key, windowLabel(len), pct.coerceIn(0.0, 100.0), reset, len)
    }
    val five = window(usage["rolling"] as? JsonObject, "opencode:five_hour", null) { Duration.ofHours(5) }
        ?: throw ApiException(changed, formatChanged = true)
    val week = window(usage["weekly"] as? JsonObject, "opencode:week", null) { Duration.ofDays(7) }
    val month = window(usage["monthly"] as? JsonObject, "opencode:month", renewAt) { r -> r?.let { monthLengthEndingAt(it) } ?: Duration.ofDays(30) }
    return listOfNotNull(five, week, month)
}

/** Console: GET opencode.ai/console/api/orgs → primo `id` di un workspace (`wrk_…` o `org_…`), come CodexBar. */
fun openCodeOrgId(json: String): String? {
    val root = runCatching { Json.parseToJsonElement(json.trim()) }.getOrNull() ?: return null
    val rows: List<JsonElement> = when (root) {
        is JsonArray -> root
        is JsonObject -> root.values.filterIsInstance<JsonArray>().flatten()   // tollerante: {"data": [...]}
        else -> emptyList()
    }
    val workspace = Regex("^(wrk_|org_)[A-Za-z0-9_-]+$")
    return rows.mapNotNull { ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.contentOrNull }
        .firstOrNull { workspace.matches(it) }
}

/**
 * Console: GET opencode.ai/console/api/go/status (con l'intestazione x-org-id) → `access.meters.fiveHour`, `week`,
 * `month`, ognuno con `usedMicroCents` e `limitMicroCents` (% = 100 × usato / limite) e `resetsAt`; il mese senza
 * `resetsAt` usa `access.endsAt`. Risposta `null` o `access: null` → nessun abbonamento Go. Come CodexBar
 * (OpenCodeGoUsageFetcher.swift, parseConsoleGoStatus); una % diretta da 0 a 1 vale come frazione.
 */
fun openCodeConsole(json: String, now: Instant): List<UsageWindow> {
    val changed = "Risposta di OpenCode cambiata."
    val noGo = "Nessun abbonamento OpenCode Go su questo account."
    val text = json.trim()
    if (text.startsWith("<")) throw ApiException("OpenCode ha risposto con una pagina web invece che con i dati " +
        "(probabile blocco o accesso scaduto).")
    val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: throw ApiException(changed, formatChanged = true)
    if (root is JsonNull) throw ApiException(noGo)
    val accessEl = (root as? JsonObject ?: throw ApiException(changed, formatChanged = true))["access"]
        ?: throw ApiException(changed, formatChanged = true)
    if (accessEl is JsonNull) throw ApiException(noGo)
    val access = accessEl as? JsonObject ?: throw ApiException(changed, formatChanged = true)
    val meters = access["meters"] as? JsonObject ?: throw ApiException(changed, formatChanged = true)
    fun num(e: JsonElement?): Double? =
        (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
    fun date(e: JsonElement?): Instant? {
        val p = e as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        val n = num(p)
        if (n != null) return when {
            n > 1e12 -> Instant.ofEpochMilli(n.toLong())
            n > 1e9 -> Instant.ofEpochMilli((n * 1000).toLong())
            else -> null
        }
        return parseInstant(p.contentOrNull)
    }
    fun window(o: JsonObject?, key: String, fallbackReset: Instant?, length: (Instant?) -> Duration): UsageWindow? {
        if (o == null) return null
        val used = listOf("usedMicroCents", "used", "usage", "consumed").firstNotNullOfOrNull { num(o[it]) }
        val limit = listOf("limitMicroCents", "limit", "total", "quota").firstNotNullOfOrNull { num(o[it]) }
        val pct: Double = if (used != null && limit != null && limit > 0) used / limit * 100 else {
            val direct = listOf("usagePercent", "usedPercent", "percentUsed", "percent").firstNotNullOfOrNull { num(o[it]) }
                ?: return null
            if (direct in 0.0..1.0) direct * 100 else direct
        }
        val reset: Instant? = listOf("resetsAt", "resetAt", "reset_at", "resets_at").firstNotNullOfOrNull { date(o[it]) }
            ?: listOf("resetInSec", "resetInSeconds").firstNotNullOfOrNull { num(o[it]) }?.takeIf { it > 0 }?.let { now.plusSeconds(it.toLong()) }
            ?: fallbackReset
        val len = length(reset)
        return UsageWindow("opencode", key, windowLabel(len), pct.coerceIn(0.0, 100.0), reset, len)
    }
    val five = window(meters["fiveHour"] as? JsonObject, "opencode:five_hour", null) { Duration.ofHours(5) }
        ?: throw ApiException(changed, formatChanged = true)
    val week = window(meters["week"] as? JsonObject, "opencode:week", null) { Duration.ofDays(7) }
    val month = window(meters["month"] as? JsonObject, "opencode:month", date(access["endsAt"])) { r ->
        r?.let { monthLengthEndingAt(it) } ?: Duration.ofDays(30)
    }
    return listOfNotNull(five, week, month)
}

/**
 * Console: GET opencode.ai/console/api/billing/status → saldo Zen solo con `billingMode` «prepaid» e `mode`
 * «pay-as-you-go» (come CodexBar, OpenCodeGoZenBalanceParser.swift); `balanceMicroCents` è una stringa di cifre
 * (anche negativa) / 100 000 000 = USD. Riga informativa «Saldo Zen» con il numero in [UsageWindow.amount]: vale
 * anche qui la soglia «Saldo prepagato basso». Altri modi o valori non leggibili → null.
 */
fun openCodeZenBalance(json: String): UsageWindow? {
    val root = runCatching { Json.parseToJsonElement(json.trim()) }.getOrNull() as? JsonObject ?: return null
    fun str(k: String): String? = (root[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.trim()
    if (str("billingMode") != "prepaid" || str("mode") != "pay-as-you-go") return null
    val raw = str("balanceMicroCents")?.takeIf { Regex("-?[0-9]{1,30}").matches(it) } ?: return null
    val v: Double = raw.toBigDecimal().movePointLeft(8).toDouble()
    return UsageWindow("opencode", "opencode:zen", "Saldo Zen", 0.0, null, null, note = moneyText(v, "USD"), amount = v)
}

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
