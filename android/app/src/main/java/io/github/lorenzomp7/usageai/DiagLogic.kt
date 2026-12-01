package io.github.lorenzomp7.usageai

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/*
 * Registro diagnostico (mod. 41), parte pura: niente android.*, così si prova con JUnit.
 *
 * Ogni riga: ora, servizio, esito, codice HTTP, host e percorso (senza query, identificativi
 * mascherati) e, solo per le risposte che non sono 2xx, i primi 300 caratteri della risposta,
 * mascherata PRIMA di essere tagliata. Mai intestazioni, parametri dell'URL, credenziali, token,
 * cookie, email o nomi. Stesse regole e stessi casi di prova di windows/usageai/diag.py.
 *
 * Costo limitato: si maschera al massimo un prefisso di DIAG_PREFIX caratteri Unicode; se il testo
 * era più lungo si tolgono anche gli ultimi DIAG_TAIL, dove un segreto spezzato dal taglio potrebbe
 * non essere più riconoscibile. Espressioni solo ASCII (niente \b né IGNORE_CASE, che in Kotlin è
 * Unicode: si usano lookaround espliciti e (?i)) e quantificatori limitati dove potrebbero diventare
 * quadratiche. I tagli contano i caratteri Unicode, come Python, e non spezzano le coppie surrogate.
 *
 * Forme NON coperte: token corti (meno di 40 caratteri) senza un prefisso noto e fuori da una chiave
 * JSON riconosciuta, per esempio in HTML o JavaScript (var token = 'abc', csrf in un attributo); JSON
 * codificato più di due volte; email scritte con escape (\u0040) o codificate con %40 fuori dai
 * percorsi; nomi e numeri di telefono nel testo libero; dati in base64 più corti di 40 caratteri.
 * Email e Bearer accettano anche caratteri e spazi non ASCII.
 */

const val DIAG_MAX_LINES = 200
const val DIAG_EXCERPT = 300
private const val DIAG_PREFIX = 16384   // caratteri mascherati al massimo
private const val DIAG_TAIL = 200       // caratteri tolti in coda quando il testo è stato troncato

// Chiavi JSON il cui valore (testo, numero di telefono, lista od oggetto) si toglie sempre.
private val diagSecretKeys = listOf(
    "token", "cookie", "secret", "password", "authorization", "api_key", "apikey", "session_key", "sessionkey",
    "email", "phone", "refresh", "jwt", "signature",
    "device_code", "user_code", "device_auth", "credential", "csrf", "session_id", "sessionid", "bearer", "private",
    "api-key", "cf_clearance",
)
// Chiavi con dati personali o identificativi: il valore diventa <id>. Anche la chiave esatta «id».
private val diagIdKeys = listOf(
    "uuid", "user_id", "userid", "account_id", "accountid", "org_id", "organization_id", "workspace_id",
    "customer_id", "customerid", "subscription_id", "stripe", "name", "login", "avatar", "address", "tracking_id",
    "image", "picture", "photo", "_list",
)
private val diagExactIdKeys = listOf("id", "_id")
// Etichette tecniche che contengono «name» ma non sono persone (display_name escluso apposta:
// in un registro da mandare a qualcuno può essere il nome dell'utente).
private val diagTechnicalKeys = listOf(
    "limit_name", "limitname", "model", "plan", "pool", "type", "kind", "metered_feature", "scope",
)

private const val DIAG_BEFORE = """(?<![A-Za-z0-9_])"""   // come \b, ma uguale in Python e in Kotlin
private const val DIAG_AFTER = """(?![A-Za-z0-9_])"""

// Chiave JSON: "chiave": oppure, dentro JSON scritto come stringa, \"chiave\":
private val diagReKeyJson = Regex("""(\\?)"([^"\\]{1,100})\1"(\s*:\s*)""")
private val diagReNumber = Regex("""-?\d+(?:\.\d+)?""")
private val diagReJwt = Regex("""(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]*""")
private val diagReKey = Regex(
    DIAG_BEFORE + """(sk-ant-[A-Za-z0-9_-]+|sk-or-[A-Za-z0-9_-]+|sk-[A-Za-z0-9]{20,}|""" +
        """gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|xai-[A-Za-z0-9]{20,}|AIza[0-9A-Za-z_-]{35,})""" + DIAG_AFTER
)
// Righe di intestazione HTTP finite nel testo: tutto il valore va via.
private val diagReHeader = Regex(
    "(?i)" + DIAG_BEFORE + """(set-cookie|cookie|authorization|proxy-authorization|x-api-key|api-key)""" +
        """([ \t]*:[ \t]*)[^\r\n]*"""
)
// Spazi, anche non ASCII (U+00A0 e simili): stessa classe in Python.
private const val DIAG_SPACE = """\s\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000\ufeff"""
private val diagReBearer = Regex("(?i)" + DIAG_BEFORE + """Bearer[""" + DIAG_SPACE + """]+[A-Za-z0-9._~+/=-]+""")
// Query di un indirizzo nel testo (può contenere codici o token).
private val diagReUrlQuery = Regex("""(https?://[^\s"'<>?#]{1,2048})\?[^\s"'<>]*""")
// Cookie e parametri nome=valore con un nome da segreto (sessionKey, __Secure-…, ory_session_…, cf_clearance).
private val diagReNameValue = Regex(
    """(?i)(?<![A-Za-z0-9_.-])(__(?:Secure|Host)-[A-Za-z0-9_.-]{1,128}|[A-Za-z0-9_.-]{0,64}""" +
        """(?:session|token|secret|passw|sid|auth|key|cookie|signature|csrf|clearance)[A-Za-z0-9_.-]{0,64})""" +
        """=([^;&\s"',]+)"""
)
// Email anche con lettere non ASCII: tutto tranne spazi e separatori, con limiti di lunghezza.
private const val DIAG_NOT_EMAIL = DIAG_SPACE + """@<>"'()\[\],;:\\/?#&=`«»"""
private val diagReEmail = Regex(
    "[^" + DIAG_NOT_EMAIL + "]{1,64}@[^" + DIAG_NOT_EMAIL + """]{1,253}\.[^""" + DIAG_NOT_EMAIL + ".]{2,24}"
)
private val diagReUuid = Regex(
    "(?i)" + DIAG_BEFORE + """[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}""" + DIAG_AFTER
)
// Sequenze lunghe di lettere e cifre (token senza prefisso noto).
private val diagReLong = Regex("""(?<![A-Za-z0-9_-])(?=[A-Za-z_-]*\d)(?=[0-9_-]*[A-Za-z])[A-Za-z0-9_-]{40,}(?![A-Za-z0-9_-])""")
private val diagReSpaces = Regex("""\s+""")
// Righe uguali di seguito (es. l'attesa di un accesso con codice): «… (×N)».
private val diagReRepeat = Regex(""" \(×(\d+)\)$""")
private val diagTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

private val diagServices = listOf(
    "claude.ai" to "claude",
    "chatgpt.com" to "codex", "auth.openai.com" to "codex",
    "gemini.google.com" to "gemini",
    "cursor.com" to "cursor",
    "api.github.com" to "copilot", "github.com" to "copilot",
    "opencode.ai" to "opencode", "ampcode.com" to "amp",
    "windsurf.com" to "windsurf", "app.devin.ai" to "windsurf",
    "perplexity.ai" to "perplexity",
    "grok.com" to "grok", "management-api.x.ai" to "xai", "x.ai" to "grok",
    "mistral.ai" to "mistral",
    "openrouter.ai" to "openrouter",
    "kimi.com" to "kimi", "moonshot.cn" to "moonshot", "moonshot.ai" to "moonshot",
    "z.ai" to "zai", "bigmodel.cn" to "zai",
    "deepseek.com" to "deepseek",
    "deepinfra.com" to "deepinfra", "fal.ai" to "fal",
)

private fun diagIsId(key: String): Boolean =
    key in diagExactIdKeys || (diagIdKeys.any { it in key } && diagTechnicalKeys.none { it in key })

/**
 * Carattere del JSON al livello giusto in posizione [p]: (carattere, larghezza). Con [esc] vuoto si legge
 * il testo com'è; con una barra rovesciata il JSON è dentro una stringa: ogni carattere preceduto dalla
 * barra vale quel carattere (larghezza 2) e un doppio apice nudo vale come fine (larghezza 0).
 */
private fun diagChar(s: String, p: Int, esc: String): Pair<Char, Int> {
    val c = s[p]
    if (esc.isEmpty()) return c to 1
    if (c == '\\') return if (p + 1 < s.length) s[p + 1] to 2 else ' ' to 0
    if (c == '"') return ' ' to 0
    return c to 1
}

/** Fine (esclusa) del valore stringa, lista od oggetto che comincia in [j]; s.length se non si chiude. */
private fun diagValueEnd(s: String, j: Int, esc: String): Int {
    var p = j
    var depth = 0
    var inString = false
    while (p < s.length) {
        val (c, w) = diagChar(s, p, esc)
        if (w == 0) return p
        p += w
        if (inString) {
            if (c == '\\') {   // carattere con escape: si salta
                if (p < s.length) {
                    val w2 = diagChar(s, p, esc).second
                    if (w2 == 0) return p
                    p += w2
                }
            } else if (c == '"') {
                inString = false
                if (depth == 0) return p
            }
        } else if (c == '"') {
            inString = true
        } else if (c == '[' || c == '{') {
            depth++
        } else if (c == ']' || c == '}') {
            depth--
            if (depth <= 0) return p
        }
    }
    return s.length
}

/** Valori delle chiavi segrete o identificative → <rimosso> / <id>, anche liste e oggetti. */
private fun diagMaskPairs(s: String): String {
    val out = StringBuilder(s.length)
    var pos = 0
    while (true) {
        val m = diagReKeyJson.find(s, pos) ?: break
        val esc = m.groupValues[1]
        val low = m.groupValues[2].lowercase()
        val j = m.range.last + 1
        val q = "$esc\""
        val secret = diagSecretKeys.any { it in low }
        val id = !secret && diagIsId(low)
        out.append(s, pos, j)
        pos = j
        if (s.startsWith(q, j)) {                                   // testo
            if (secret || id) {
                out.append(q).append(if (secret) "<rimosso>" else "<id>").append(q)
                pos = diagValueEnd(s, j, esc)
            }
        } else if (j < s.length && (s[j] == '[' || s[j] == '{')) {  // lista od oggetto
            if (secret || id) {
                out.append(if (secret) "<rimosso>" else "<id>")
                pos = diagValueEnd(s, j, esc)
            } else {
                out.append(s[j])
                pos = j + 1                                        // si guarda dentro
            }
        } else {
            val num = diagReNumber.matchAt(s, j)
            if (num != null) {                                     // numero: resta, tranne segreti e id
                out.append(
                    when {
                        secret -> "<rimosso>"
                        id -> "<id>"
                        else -> num.value
                    }
                )
                pos = num.range.last + 1
            }
        }
    }
    out.append(s, pos, s.length)
    return out.toString()
}

/** Toglie segreti e dati personali da un testo qualsiasi (JSON, HTML, messaggi). */
fun maskSecrets(text: String): String {
    var s = diagMaskPairs(text)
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

/** Primi [n] caratteri Unicode di [s] (senza spezzare le coppie surrogate). */
private fun diagTakeCodePoints(s: String, n: Int): String {
    if (n <= 0) return ""
    if (s.codePointCount(0, s.length) <= n) return s
    return s.substring(0, s.offsetByCodePoints(0, n))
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

private fun diagIsAsciiDigit(c: Char) = c in '0'..'9'
private fun diagIsAsciiLetter(c: Char) = c in 'a'..'z' || c in 'A'..'Z'

private fun diagSegment(seg: String): String {
    val id = diagReUuid.matches(seg) || diagReEmail.containsMatchIn(seg) || "%40" in seg.uppercase() ||
        (seg.length >= 4 && seg.all { diagIsAsciiDigit(it) }) ||
        (seg.length >= 20 && seg.any { diagIsAsciiDigit(it) } && seg.any { diagIsAsciiLetter(it) })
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

/** Primi [DIAG_EXCERPT] caratteri del testo mascherato (maschera prima, poi taglia). */
private fun diagExcerpt(text: String): String {
    val prefix = diagTakeCodePoints(text, DIAG_PREFIX)
    var s = maskSecrets(prefix)
    if (prefix.length < text.length) {   // un segreto spezzato dal taglio può non essere riconosciuto: via la coda
        s = diagTakeCodePoints(s, s.codePointCount(0, s.length) - DIAG_TAIL)
    }
    return diagTakeCodePoints(diagReSpaces.replace(s, " ").trim(' '), DIAG_EXCERPT)
}

/** Riga di una risposta HTTP. Per le risposte 2xx niente estratto: contengono i dati dell'account. */
fun diagLine(at: Instant, url: String, status: Int, body: String, zone: ZoneId = ZoneId.systemDefault()): String {
    val parts = mutableListOf(
        diagTime.format(at.atZone(zone)), serviceOfUrl(url), diagOutcome(status), "HTTP $status", maskedPath(url),
    )
    if (status !in 200..299) parts.add(diagExcerpt(body))
    return parts.joinToString(" · ")
}

fun diagNetLine(at: Instant, url: String, message: String, zone: ZoneId = ZoneId.systemDefault()): String =
    listOf(
        diagTime.format(at.atZone(zone)), serviceOfUrl(url), "errore di rete", "HTTP –",
        maskedPath(url), diagExcerpt(message),
    ).joinToString(" · ")

/**
 * Registro circolare: aggiunge [line] (senza ritorni a capo) e tiene solo le ultime [max] righe.
 * Se la riga è uguale all'ultima a parte l'ora (es. l'attesa di un accesso con codice, ogni 5 s),
 * prende il suo posto con il conteggio «(×N)», così non spinge fuori le righe utili.
 */
fun appendDiag(lines: List<String>, line: String, max: Int = DIAG_MAX_LINES): List<String> {
    val clean = line.replace('\r', ' ').replace('\n', ' ')
    val last = lines.lastOrNull()
    if (last != null) {
        val m = diagReRepeat.find(last)
        val base = if (m != null) last.substring(0, m.range.first) else last
        val same = base.substringAfter(" · ", "")
        if (same.isNotEmpty() && same == clean.substringAfter(" · ", "")) {
            val n = (m?.groupValues?.get(1)?.toIntOrNull() ?: 1) + 1
            return (lines.dropLast(1) + "$clean (×$n)").takeLast(max)
        }
    }
    return (lines + clean).takeLast(max)
}
