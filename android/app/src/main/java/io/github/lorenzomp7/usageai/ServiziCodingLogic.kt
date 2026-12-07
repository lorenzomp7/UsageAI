package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Servizi per chi programma della quarta tornata (B1): OpenCode (mod. 16), Amp (mod. 17), Windsurf (mod. 18).
 * Logica pura, senza Android: gli indirizzi non sono documentati, sono quelli che usa CodexBar (MIT, commit
 * a26ca57). Le fixture costruite vanno confermate con una registrazione vera. È la stessa dell'app Windows:
 * windows/usageai/providers/{opencode,amp,windsurf}.py.
 */

/** Anno 3000 in secondi Unix: oltre non è un'ora vera (reset ignoto, mai un'eccezione). Come windsurf.py e opencode.py. */
internal const val CODING_MAX_EPOCH = 32_503_680_000L

/** Come has_control_chars in providers/base.py: U+0000-U+001F e U+007F-U+009F. */
fun hasControlChars(s: String): Boolean = s.any { Character.isISOControl(it) }

/**
 * Token per «Authorization: Bearer» (Amp, chiave di OpenCode Go), senza spazi ai lati. Con caratteri di controllo
 * (a capo, tabulazioni…) lo rifiuto prima della richiesta: l'errore di OkHttp conterrebbe il valore. Il messaggio
 * non lo ripete. Come bearer_token in providers/base.py.
 */
fun codingBearerToken(credential: String, what: String): String {
    val token = credential.trim()
    if (hasControlChars(token)) throw AuthException("$what contiene caratteri non validi (a capo, tabulazioni o simili): incollalo di nuovo.")
    return token
}

// ---------------- OpenCode (mod. 16) ----------------

/** Data in secondi, millisecondi o ISO (come OpenCodeWebParsing.dateValue); oltre l'anno 3000 → null. */
private fun openCodeDate(e: JsonElement?): Instant? {
    val p = e as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    val n = p.contentOrNull?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
    if (n != null) return when {
        n > 1e12 -> if (n / 1000 <= CODING_MAX_EPOCH) Instant.ofEpochMilli(n.toLong()) else null
        n > 1e9 -> if (n <= CODING_MAX_EPOCH) Instant.ofEpochMilli((n * 1000).toLong()) else null
        else -> null
    }
    return parseInstant(p.contentOrNull)?.takeIf { it.epochSecond <= CODING_MAX_EPOCH }
}

/** now + secondi; null se mancano, non sono positivi o portano oltre l'anno 3000. */
private fun openCodeResetIn(secs: Double?, now: Instant): Instant? =
    secs?.takeIf { it > 0 && now.epochSecond + it <= CODING_MAX_EPOCH }?.let { now.plusSeconds(it.toLong()) }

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
    fun date(e: JsonElement?): Instant? = openCodeDate(e)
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
        val reset: Instant? = openCodeResetIn(resetInKeys.firstNotNullOfOrNull { num(o[it]) }, now)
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
    fun date(e: JsonElement?): Instant? = openCodeDate(e)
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
            ?: openCodeResetIn(listOf("resetInSec", "resetInSeconds").firstNotNullOfOrNull { num(o[it]) }, now)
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

// ---------------- Amp (mod. 17) ----------------

/**
 * Risposta di POST ampcode.com/api/internal?userDisplayBalanceInfo (come CodexBar, Amp/AmpUsageFetcher.swift):
 * `{"ok": true, "result": {"displayText": "…"}}`, lo stesso testo che stampa «amp usage». `ok: false` con
 * `error.code` «auth-required» = token non valido.
 */
fun ampDisplayText(json: String): String {
    val changed = "Risposta di Amp cambiata."
    val text = json.trim()
    if (text.startsWith("<")) throw ApiException("Amp ha risposto con una pagina web invece che con i dati " +
        "(probabile blocco o accesso scaduto).")
    val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject
        ?: throw ApiException(changed, formatChanged = true)
    val ok: Boolean? = (root["ok"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
    if (ok != true) {
        val error = root["error"] as? JsonObject
        fun field(k: String): String? = (error?.get(k) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.trim()
        if (field("code") == "auth-required") throw AuthException("Accesso ad Amp scaduto: esegui «amp login» o crea un token nuovo.")
        if (ok == false) throw ApiException("Amp ha risposto con un errore" +
            (field("message")?.takeIf { it.isNotEmpty() }?.let { ": «${it.take(200)}»" } ?: "") + ".")
        throw ApiException(changed, formatChanged = true)
    }
    return ((root["result"] as? JsonObject)?.get("displayText") as? JsonPrimitive)?.takeIf { it !is JsonNull }
        ?.contentOrNull?.takeIf { it.isNotBlank() } ?: throw ApiException(changed, formatChanged = true)
}

/**
 * Righe del testo di Amp (API o «amp usage»), tolti i codici ANSI e i «**». Frasi da CodexBar
 * (Amp/AmpUsageParser.swift e i suoi test, MIT):
 * - «Amp Free: $6/$10 remaining (replenishes +$0.5/hour)» → `amp:free`, usato = (quota − rimasti)/quota; durata =
 *   quota / ricarica oraria (ore, almeno 1); reset = quando torna piena (now + usato / ricarica); senza ricarica
 *   durata e reset ignoti;
 * - «Amp Free: 80% remaining today (resets daily)» → usato 20%, durata 24 h, reset alle 20:00 di New York
 *   ([ampNextFreeReset], docs/amp.md di CodexBar) se il testo dice «today» o «resets daily»;
 * - «Amp <piano> Tier: agent usage $18.57 of $20 remaining … resets upon renewal in 27 days» (anche «period
 *   AAAA-MM-GG to AAAA-MM-GG») → `amp:agent` «Agent del piano <piano>»: reset = fine del periodo (mezzanotte UTC)
 *   o now + N giorni/mesi; durata = periodo o 30 giorni. Da confermare con un testo vero di un piano a pagamento;
 * - solo se manca la riga «Tier», le frasi più vecchie «Subscription <piano>: 92% other usage and 50% orb usage
 *   remaining - resets upon renewal in 12 days» e «Amp <piano> Subscription: …» → `amp:agent`, usato = 100 − other
 *   (l'orb non conta), reset = now + N giorni/mesi, durata 30 giorni;
 * - «Individual credits: $20 remaining» → `amp:credits` (con [UsageWindow.amount]); «Workspace <nome>: $X
 *   remaining» → `amp:ws:<nome>`; «Workspace <nome>: usage paid by your enterprise» → `amp:ent:<nome>`.
 * Nessuna riga riconosciuta: senza «Signed in as» e con «not logged in»/«log in»/«login»/«sign in» → accesso
 * scaduto, altrimenti formato cambiato (rev. 6: una parola di login in un nome non conta se ci sono righe). [zone]
 * serve solo per sommare i mesi (il fuso del dispositivo, anche su Windows).
 */
fun ampWindows(text: String, now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<UsageWindow> {
    val clean = text.replace(Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]"), "").replace("**", "")
    val amt = "([0-9][0-9,]*(?:\\.[0-9]+)?)"
    fun n(s: String): Double? = s.replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() }
    val out = mutableListOf<UsageWindow>()

    val free = Regex("(?im)^\\s*Amp Free:\\s*\\$?" + amt + "\\s*/\\s*\\$?" + amt +
        "\\s+remaining(?:\\s*\\(replenishes\\s*\\+\\$?" + amt + "\\s*/\\s*hour\\))?").find(clean)
    val freeRemaining = free?.let { n(it.groupValues[1]) }
    val freeQuota = free?.let { n(it.groupValues[2]) }
    if (freeRemaining != null && freeQuota != null && freeQuota > 0) {
        val used = (freeQuota - freeRemaining).coerceAtLeast(0.0)
        val rate: Double? = free.groupValues[3].takeIf { it.isNotEmpty() }?.let { n(it) }?.takeIf { it > 0 }
        // Ritmo minuscolo → durate enormi (D10): durata e reset ignoti, mai un'eccezione.
        val length: Duration? = rate?.takeIf { safeDurationSeconds(freeQuota / it * 3600) != null }
            ?.let { Duration.ofHours(maxOf(1L, Math.round(freeQuota / it))) }
        val reset: Instant? = if (rate != null && used > 0) safePlusSeconds(now, Math.round(used / rate * 3600).toDouble()) else null
        out += UsageWindow("amp", "amp:free", "Amp Free", (used / freeQuota * 100).coerceIn(0.0, 100.0), reset, length)
    } else {
        Regex("(?im)^\\s*Amp Free:\\s*" + amt + "\\s*%\\s+remaining(\\s+today)?(?:\\s*(\\(resets\\s+daily\\)))?")
            .find(clean)?.let { m ->
                val remaining = n(m.groupValues[1]) ?: return@let
                val daily = m.groupValues[2].isNotEmpty() || m.groupValues[3].isNotEmpty()
                out += UsageWindow("amp", "amp:free", "Amp Free", 100.0 - remaining.coerceIn(0.0, 100.0),
                    if (daily) ampNextFreeReset(now) else null, Duration.ofHours(24))
            }
    }

    val tier = Regex("(?im)^\\s*Amp\\s+([^\\r\\n]+?)\\s+Tier:\\s*agent\\s+usage\\s+\\$" + amt + "\\s+of\\s+\\$" + amt +
        "\\s+remaining\\b([^\\r\\n]*?)resets\\s+upon\\s+renewal\\s+in\\s+([0-9][0-9,]*)\\s+(days?|months?)\\b")
        .find(clean)
    tier?.let { m ->
        val remaining = n(m.groupValues[2]) ?: return@let
        val limit = n(m.groupValues[3])?.takeIf { it > 0 } ?: return@let
        val period = Regex("\\bperiod\\s+(\\d{4}-\\d{2}-\\d{2})\\s+to\\s+(\\d{4}-\\d{2}-\\d{2})\\b").find(m.groupValues[4])
            ?.let { p -> runCatching { LocalDate.parse(p.groupValues[1]) to LocalDate.parse(p.groupValues[2]) }.getOrNull() }
            ?.takeIf { (start, end) -> end.isAfter(start) }
        val count: Long = m.groupValues[5].replace(",", "").toLongOrNull()?.takeIf { it in 0..1200 } ?: return@let
        val reset: Instant = period?.second?.atStartOfDay(ZoneOffset.UTC)?.toInstant()
            ?: if (m.groupValues[6].lowercase().startsWith("month")) now.atZone(zone).plusMonths(count).toInstant()
            else now.plusSeconds(count * 86_400)
        val length: Duration = period?.let { (start, end) -> Duration.ofDays(end.toEpochDay() - start.toEpochDay()) }
            ?: Duration.ofDays(30)
        out += UsageWindow("amp", "amp:agent", "Agent del piano ${m.groupValues[1].trim()}",
            ((limit - remaining) / limit * 100).coerceIn(0.0, 100.0), reset, length)
    }

    if (tier == null) {
        val suffix = "\\s*" + amt + "\\s*%\\s+other\\s+usage\\s+and\\s+" + amt +
            "\\s*%\\s+orb\\s+usage\\s+remaining\\s*-\\s*resets\\s+upon\\s+renewal\\s+in\\s+" +
            "([0-9][0-9,]*)\\s+(days?|months?)(?:\\s+-\\s+https?://\\S+)?\\s*$"
        listOf(Regex("(?im)^\\s*Subscription\\s+(.+?):$suffix"), Regex("(?im)^\\s*Amp\\s+(.+?)\\s+Subscription:$suffix"))
            .firstNotNullOfOrNull { it.find(clean) }?.let { m ->
                val plan = m.groupValues[1].trim().takeIf { it.isNotEmpty() } ?: return@let
                val other = n(m.groupValues[2]) ?: return@let
                val count: Long = m.groupValues[4].replace(",", "").toLongOrNull()?.takeIf { it in 0..1200 } ?: return@let
                val reset: Instant = if (m.groupValues[5].lowercase().startsWith("month")) now.atZone(zone).plusMonths(count).toInstant()
                    else now.plusSeconds(count * 86_400)
                out += UsageWindow("amp", "amp:agent", "Agent del piano $plan", 100.0 - other.coerceIn(0.0, 100.0),
                    reset, Duration.ofDays(30))
            }
    }

    Regex("(?im)^\\s*Individual credits:\\s*\\$?" + amt + "\\s+remaining").find(clean)?.let { m ->
        val v = n(m.groupValues[1]) ?: return@let
        out += UsageWindow("amp", "amp:credits", "Crediti personali", 0.0, null, null, note = moneyText(v, "USD"), amount = v)
    }
    Regex("(?im)^\\s*Workspace\\s+(.+?):\\s*\\$?" + amt + "\\s+remaining").findAll(clean).forEach { m ->
        val name = m.groupValues[1].trim().takeIf { it.isNotEmpty() } ?: return@forEach
        val v = n(m.groupValues[2]) ?: return@forEach
        out += UsageWindow("amp", "amp:ws:$name", "Crediti workspace $name", 0.0, null, null, note = moneyText(v, "USD"))
    }
    Regex("(?im)^\\s*Workspace\\s+(.+?):\\s*usage\\s+paid\\s+by\\s+your\\s+enterprise\\b").findAll(clean).forEach { m ->
        val name = m.groupValues[1].trim().takeIf { it.isNotEmpty() } ?: return@forEach
        out += UsageWindow("amp", "amp:ent:$name", "Workspace $name", 0.0, null, null, note = "pagato dall'azienda")
    }
    if (out.isEmpty()) {
        // Rev. 6, S8: «login» vale solo senza righe riconosciute («Workspace Login Crew» non è un accesso scaduto).
        val lower = clean.lowercase()
        if (!Regex("(?im)^\\s*Signed in as\\s+\\S").containsMatchIn(clean) &&
            listOf("not logged in", "log in", "login", "sign in").any { it in lower }) {
            throw AuthException("Accesso ad Amp scaduto: esegui «amp login» o crea un token nuovo.")
        }
        throw ApiException("Risposta di Amp cambiata.", formatChanged = true)
    }
    return out.distinctBy { it.key }
}

/** Prossime 20:00 di America/New_York dopo [now]: l'azzeramento giornaliero di Amp Free (docs/amp.md di CodexBar). */
fun ampNextFreeReset(now: Instant): Instant {
    val ny = ZoneId.of("America/New_York")
    var t = now.atZone(ny).toLocalDate().atTime(20, 0).atZone(ny)
    if (!t.toInstant().isAfter(now)) t = t.plusDays(1)
    return t.toInstant()
}

// ---------------- Windsurf (mod. 18) ----------------

/** I 4 valori del localStorage di windsurf.com (o app.devin.ai) che servono a GetPlanStatus. */
data class WindsurfAuth(val session: String, val auth1: String, val account: String, val org: String)

/**
 * Sessione di Windsurf dal JSON incollato (o letto nella WebView): `devin_session_token`, `devin_auth1_token`,
 * `devin_account_id`, `devin_primary_org_id`, anche nelle varianti camelCase che accetta CodexBar
 * (WindsurfWebFetcher.swift, sessionAuth). Valori vuoti o mancanti → null. Il JSON può stare su più righe. Un
 * valore con caratteri di controllo → [AuthException] (finirebbe in un'intestazione HTTP, e l'errore di OkHttp lo
 * ripeterebbe); il messaggio non lo contiene.
 */
fun windsurfAuth(credential: String): WindsurfAuth? {
    var text = credential.trim()
    if (text.length >= 2 && text.startsWith("'") && text.endsWith("'")) text = text.substring(1, text.length - 1).trim()
    val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
    fun pick(vararg keys: String): String? {
        for (k in keys) {
            val p = root[k] as? JsonPrimitive ?: continue
            if (p is JsonNull) continue
            if (!p.isString && p.booleanOrNull != null) continue   // rev. 6: un booleano non è un token (come Windows)
            val v = p.contentOrNull?.trim() ?: continue
            if (v.isNotEmpty()) return v
        }
        return null
    }
    val auth = WindsurfAuth(
        session = pick("devin_session_token", "devinSessionToken", "sessionToken") ?: return null,
        auth1 = pick("devin_auth1_token", "devinAuth1Token", "auth1Token") ?: return null,
        account = pick("devin_account_id", "devinAccountId", "accountID", "accountId") ?: return null,
        org = pick("devin_primary_org_id", "devinPrimaryOrgId", "primaryOrgID", "primaryOrgId") ?: return null,
    )
    if (listOf(auth.session, auth.auth1, auth.account, auth.org).any { hasControlChars(it) }) {
        throw AuthException("Sessione di Windsurf non valida: un valore contiene caratteri di controllo (a capo, " +
            "tabulazioni o simili). Copiala di nuovo.")
    }
    return auth
}

/**
 * «Accedi» di Windsurf (rev. 6, S3): il pacchetto letto dal localStorage vale solo se il token di sessione è diverso
 * da quello della credenziale già salvata. Al primo caricamento la pagina ha ancora la sessione scaduta: risalvarla
 * dava di nuovo «accesso scaduto», in un giro senza fine. Niente di salvato, o salvato illeggibile → nuovo.
 */
fun windsurfBundleIsNew(saved: String?, found: WindsurfAuth): Boolean =
    saved == null || runCatching { windsurfAuth(saved) }.getOrNull()?.session != found.session

/** Esito di un tentativo di «Accedi» di Windsurf: tentativi sulla stessa pagina, tentativi in tutto, se avvisare adesso. */
data class WindsurfSameStep(val count: Int, val total: Int, val warn: Boolean)

/** Tentativi con la sessione già salvata, su qualunque pagina, dopo i quali si avvisa comunque (terza revisione di B1). */
const val WINDSURF_SAME_MAX_TOTAL = 6

/**
 * Vero se [a] e [b] sono la stessa pagina per «Accedi» di Windsurf: stesso host e stesso percorso; schema, query e
 * frammento non contano (una pagina che cambia «?t=» o «#» a ogni lettura resta la stessa). Null solo con null.
 * Rev. 7 (M6, D48): un URI analizzabile senza host (about:blank, data:, file:///) non è mai la stessa pagina, neanche
 * di sé stesso: una pagina vuota fra due redirect non fa crescere il contatore. Non analizzabile: ripiego per stringa.
 */
fun windsurfSamePage(a: String?, b: String?): Boolean {
    if (a == null || b == null) return a == b
    fun pagina(u: String): String? {
        val uri = runCatching { java.net.URI(u) }.getOrNull()
            ?: return u.substringBefore('#').substringBefore('?').trimEnd('/')
        val host = uri.host?.lowercase()?.trimEnd('.')
        if (host.isNullOrEmpty()) return null
        return host + (uri.rawPath ?: "").trimEnd('/')
    }
    val pa = pagina(a) ?: return false
    val pb = pagina(b) ?: return false
    return pa == pb
}

/**
 * «Accedi» di Windsurf (revisione di B1): conta i tentativi con la sessione già salvata ([same] vero) sulla stessa
 * pagina ([windsurfSamePage]); una pagina nuova ([url] diversa da [lastUrl], come in una catena di redirect) azzera
 * quel contatore. Si avvisa al terzo tentativo sulla stessa pagina oppure, comunque, al [WINDSURF_SAME_MAX_TOTAL]-esimo
 * in tutto ([total], mai azzerato: copre una pagina che rimbalza fra /a e /b), una volta sola ([warned] = già
 * avvisato, tenuto a parte da chi chiama). Un tentativo senza i 4 valori (pagina ancora vuota) non conta.
 */
fun windsurfSameSessionStep(count: Int, total: Int, lastUrl: String?, url: String?, same: Boolean, warned: Boolean): WindsurfSameStep {
    val base = if (!windsurfSamePage(url, lastUrl)) 0 else count
    if (!same) return WindsurfSameStep(base, total, false)
    val next = base + 1
    val tot = total + 1
    return WindsurfSameStep(next, tot, (next >= 3 || tot >= WINDSURF_SAME_MAX_TOTAL) && !warned)
}

/** Rev. 7 (M3, D45): nuovi tentativi da soli dopo un salvataggio fallito di «Accedi» di Windsurf. */
const val WINDSURF_SAVE_RETRY_MAX = 3

/**
 * Rev. 7 (M3, D45): dopo il salvataggio fallito numero [falliti] (contato da LoginActivity) si riprova da soli fra 3 s,
 * al massimo [WINDSURF_SAVE_RETRY_MAX] volte; poi, come prima, si riprova al prossimo caricamento della pagina.
 */
fun windsurfNuovoTentativoDopoErrore(falliti: Int): Boolean = falliti in 1..WINDSURF_SAVE_RETRY_MAX

/**
 * «Accedi» di Windsurf (LoginActivity): i 4 valori del localStorage si leggono solo da una pagina https di
 * windsurf.com (o di un suo sottodominio) o di app.devin.ai, mai da un'altra origine aperta nella WebView (per
 * esempio la pagina di accesso di un altro sito).
 */
fun windsurfLoginHostOk(url: String?): Boolean {
    val uri = runCatching { java.net.URI(url ?: return false) }.getOrNull() ?: return false
    if (uri.scheme?.lowercase() != "https") return false
    val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
    return host == "windsurf.com" || host.endsWith(".windsurf.com") || host == "app.devin.ai"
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
 * secondi Unix. Usato = 100 − rimasta. Con il reset presente e la % assente la riga non c'è, come in CodexBar: in
 * protobuf 3 uno zero non viaggia, ma la % può mancare anche per altri motivi e un 100% inventato farebbe partire
 * gli avvisi. Le durate (1 giorno, 7 giorni) non vengono da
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
    fun epoch(v: Long?): Instant? = v?.takeIf { it in 1..CODING_MAX_EPOCH }?.let { Instant.ofEpochSecond(it) }

    val status: List<PbField> = decode(bytesOf(decode(body), 1) ?: throw ApiException(unreadable, formatChanged = true))
    val out = mutableListOf<UsageWindow>()
    fun quota(pctField: Int, resetField: Int, key: String, label: String, length: Duration) {
        val reset: Instant? = epoch(varintOf(status, resetField))
        val remaining: Long = varintOf(status, pctField) ?: return   // anche con il reset: niente falso 100%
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
