package io.github.lorenzomp7.usageai

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/*
 * Registro diagnostico (mod. 41), parte pura: niente android.*, così si prova con JUnit.
 *
 * Ogni riga: ora, servizio, esito, codice HTTP, host e percorso (senza query, identificativi
 * mascherati) e i primi 300 caratteri della risposta, mascherata PRIMA di essere tagliata.
 * Mai intestazioni, parametri dell'URL, credenziali, token, cookie, email o nomi.
 * Stesse regole e stessi casi di prova di windows/usageai/diag.py.
 */

const val DIAG_MAX_LINES = 200
const val DIAG_EXCERPT = 300

// Chiavi JSON il cui valore testuale si toglie sempre.
private val diagSecretKeys = listOf(
    "token", "cookie", "secret", "password", "authorization", "api_key", "apikey", "session_key", "sessionkey",
    "email", "phone", "refresh", "jwt", "signature",
    "device_code", "user_code", "credential", "csrf", "session_id", "sessionid", "bearer", "private", "api-key",
)
// Chiavi con dati personali o identificativi: il valore diventa <id>.
private val diagIdKeys = listOf(
    "uuid", "user_id", "userid", "account_id", "accountid", "org_id", "organization_id", "workspace_id",
    "customer_id", "subscription_id", "stripe", "name", "login", "avatar", "address", "tracking_id",
)
// Etichette tecniche che contengono «name» ma non sono persone (display_name escluso apposta:
// in un registro da mandare a qualcuno può essere il nome dell'utente).
private val diagTechnicalKeys = listOf(
    "limit_name", "limitname", "model", "plan", "pool", "type", "kind", "metered_feature", "scope",
)

// "chiave":"valore" oppure "chiave":123, anche dentro JSON scritto come stringa (\"chiave\":\"valore\").
private val diagRePair = Regex("""(\\?)"([^"\\]{1,100})\1"(\s*:\s*)(?:\1"((?:[^"\\]|\\.)*?)\1"|(-?\d+(?:\.\d+)?))""")
private val diagReJwt = Regex("""eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]*""")
private val diagReKey = Regex(
    """\b(sk-ant-[A-Za-z0-9_-]+|sk-or-[A-Za-z0-9_-]+|sk-[A-Za-z0-9]{20,}|""" +
        """gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|xai-[A-Za-z0-9]{20,})"""
)
// Righe di intestazione HTTP finite nel testo: tutto il valore va via.
private val diagReHeader = Regex(
    """\b(set-cookie|cookie|authorization|proxy-authorization|x-api-key|api-key)([ \t]*:[ \t]*)[^\r\n]*""",
    RegexOption.IGNORE_CASE,
)
private val diagReBearer = Regex("""\bBearer\s+[A-Za-z0-9._~+/=-]+""", RegexOption.IGNORE_CASE)
// Query di un indirizzo nel testo (può contenere codici o token).
private val diagReUrlQuery = Regex("""(https?://[^\s"'<>?#]+)\?[^\s"'<>]*""")
// Cookie e parametri nome=valore con un nome da segreto (sessionKey, __Secure-…, ory_session_…).
private val diagReNameValue = Regex(
    """(?<![A-Za-z0-9_.-])(__(?:Secure|Host)-[A-Za-z0-9_.-]+|[A-Za-z0-9_.-]*""" +
        """(?:session|token|secret|passw|sid|auth|key|cookie|signature|csrf)[A-Za-z0-9_.-]*)=([^;&\s"',]+)""",
    RegexOption.IGNORE_CASE,
)
private val diagReEmail = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
private val diagReUuid = Regex(
    """\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b""", RegexOption.IGNORE_CASE,
)
// Sequenze lunghe di lettere e cifre (token senza prefisso noto).
private val diagReLong = Regex("""(?<![A-Za-z0-9_-])(?=[A-Za-z_-]*\d)(?=[0-9_-]*[A-Za-z])[A-Za-z0-9_-]{40,}(?![A-Za-z0-9_-])""")
private val diagReSpaces = Regex("""\s+""")
private val diagTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

private val diagServices = listOf(
    "claude.ai" to "claude",
    "chatgpt.com" to "codex", "auth.openai.com" to "codex",
    "gemini.google.com" to "gemini",
    "cursor.com" to "cursor",
    "api.github.com" to "copilot", "github.com" to "copilot",
    "perplexity.ai" to "perplexity",
    "grok.com" to "grok", "x.ai" to "grok",
    "mistral.ai" to "mistral",
    "openrouter.ai" to "openrouter",
    "kimi.com" to "kimi", "moonshot.cn" to "kimi", "moonshot.ai" to "kimi",
)

private fun diagIsId(key: String): Boolean =
    diagIdKeys.any { it in key } && diagTechnicalKeys.none { it in key }

/** Toglie segreti e dati personali da un testo qualsiasi (JSON, HTML, messaggi). */
fun maskSecrets(text: String): String {
    var s = diagRePair.replace(text) { m ->
        val esc = m.groupValues[1]
        val key = m.groupValues[2]
        val sep = m.groupValues[3]
        val low = key.lowercase()
        val q = "$esc\""
        val value: String? = if (m.groups[4] != null) {
            when {
                diagSecretKeys.any { it in low } -> "$q<rimosso>$q"
                diagIsId(low) -> "$q<id>$q"
                else -> null   // testo normale: lo pulisce il resto di maskSecrets
            }
        } else {
            when {
                "phone" in low -> "<rimosso>"
                diagIsId(low) -> "<id>"
                else -> null   // numeri (percentuali, contatori): restano
            }
        }
        if (value == null) m.value else "$q$key$q$sep$value"
    }
    s = diagReJwt.replace(s) { "<rimosso>" }
    s = diagReKey.replace(s) { "<rimosso>" }
    s = diagReHeader.replace(s) { it.groupValues[1] + it.groupValues[2] + "<rimosso>" }
    s = diagReBearer.replace(s) { "Bearer <rimosso>" }
    s = diagReUrlQuery.replace(s) { it.groupValues[1] + "?<rimosso>" }
    s = diagReNameValue.replace(s) { it.groupValues[1] + "=<rimosso>" }
    s = diagReEmail.replace(s) { "utente@example.com" }
    s = diagReUuid.replace(s) { "<id>" }
    s = diagReLong.replace(s) { "<rimosso>" }
    return s
}

/** (host in minuscolo senza credenziali né porta, percorso senza query né frammento). */
private fun diagUrlParts(url: String): Pair<String, String> {
    val u = url.trim()
    val schemeEnd = u.indexOf("://")
    if (schemeEnd < 0) return "" to u.substringBefore('?').substringBefore('#')
    val rest = u.substring(schemeEnd + 3)
    val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
    val host = rest.substring(0, authorityEnd).substringAfterLast('@').substringBefore(':').lowercase()
    val path = rest.substring(authorityEnd).substringBefore('?').substringBefore('#')
    return host to path
}

fun serviceOfUrl(url: String): String {
    val (host, path) = diagUrlParts(url)
    if ((host == "github.com" || host.endsWith(".github.com")) && "/releases/" in path) {
        return "aggiornamenti"   // update-android.json e APK di UsageAI, non Copilot
    }
    for ((domain, name) in diagServices) {
        if (host == domain || host.endsWith(".$domain")) return name
    }
    return host.ifEmpty { "sconosciuto" }
}

private fun diagSegment(seg: String): String {
    val id = diagReUuid.matches(seg) || diagReEmail.containsMatchIn(seg) ||
        (seg.length >= 4 && seg.all { it.isDigit() }) ||
        (seg.length >= 20 && seg.any { it.isDigit() } && seg.any { it.isLetter() })
    return if (id) "<id>" else seg
}

/** host/percorso senza query, frammento, porta e credenziali; identificativi → <id>. */
fun maskedPath(url: String): String {
    val (host, path) = diagUrlParts(url)
    return maskSecrets(host + path.split("/").joinToString("/") { diagSegment(it) })
}

fun diagOutcome(status: Int): String = when {
    status == 200 -> "ok"
    status == 401 || status == 403 -> "accesso negato"
    status == 429 -> "troppe richieste"
    status >= 500 -> "errore del servizio"
    else -> "risposta inattesa"
}

private fun diagExcerpt(text: String): String =
    diagReSpaces.replace(maskSecrets(text), " ").trim().take(DIAG_EXCERPT)

fun diagLine(at: Instant, url: String, status: Int, body: String, zone: ZoneId = ZoneId.systemDefault()): String =
    listOf(
        diagTime.format(at.atZone(zone)), serviceOfUrl(url), diagOutcome(status), "HTTP $status",
        maskedPath(url), diagExcerpt(body),
    ).joinToString(" · ")

fun diagNetLine(at: Instant, url: String, message: String, zone: ZoneId = ZoneId.systemDefault()): String =
    listOf(
        diagTime.format(at.atZone(zone)), serviceOfUrl(url), "errore di rete", "HTTP –",
        maskedPath(url), diagExcerpt(message),
    ).joinToString(" · ")

/** Registro circolare: aggiunge [line] (senza ritorni a capo) e tiene solo le ultime [max] righe. */
fun appendDiag(lines: List<String>, line: String, max: Int = DIAG_MAX_LINES): List<String> =
    (lines + line.replace('\r', ' ').replace('\n', ' ')).takeLast(max)
