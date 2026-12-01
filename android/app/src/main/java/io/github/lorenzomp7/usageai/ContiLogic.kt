package io.github.lorenzomp7.usageai

/**
 * Logica pura degli account in più (mod. 20 e 60, D13): lo stesso servizio con più account (es. Claude «Lavoro»).
 * Niente Android: si prova con JUnit (ContiSuperficiTest). È la stessa dell'app Windows: windows/usageai/conti.py.
 *
 * - Un account in più ha il numero 2 o 3 e l'id «servizio:@n» (es. «claude:@2»): è la chiave della sua credenziale
 *   (cifrata nel Keystore come quella del principale), del suo errore, della sua cache e dei token rinnovati.
 * - Le sue finestre hanno provider = servizio («claude») e chiave «claude:@2:five_hour», etichetta
 *   «Lavoro · Sessione 5 ore»: nomi, gruppi di notifiche, storico, avvisi e widget funzionano come per il principale.
 * - L'account principale non cambia: chiavi e stato di oggi restano.
 */

const val MAX_ACCOUNTS = 3   // compreso il principale (mod. 60)

/** Account in più di [service], numero [n] (2..MAX_ACCOUNTS), con il nome scelto dall'utente. */
data class ExtraAccount(val service: String, val n: Int, val name: String) {
    companion object {
        /** Caratteri vietati nel nome: separano i campi nelle preferenze e nelle chiavi. */
        const val FORBIDDEN = ":;,="

        /** Nome dell'account: da 1 a 20 caratteri (senza spazi ai lati), senza «:» «;» «,» «=» e senza a capo. */
        fun validName(name: String): Boolean {
            val t = name.trim()
            return t.length in 1..20 && t == name && t.none { it in FORBIDDEN || it.isISOControl() }
        }
    }
}

/** Id dell'account: «claude:@2». */
fun accountId(service: String, n: Int): String = "$service:@$n"

/** Vero per «servizio:@n» con n da 2 a MAX_ACCOUNTS e un servizio senza «:». */
fun isAccountId(id: String): Boolean {
    val i = id.indexOf(":@")
    if (i <= 0) return false
    val base = id.substring(0, i)
    val n = id.substring(i + 2).toIntOrNull() ?: return false
    return ':' !in base && id.substring(i + 2) == n.toString() && n in 2..MAX_ACCOUNTS
}

/** Servizio di un id: «claude:@2» → «claude»; un id di servizio resta com'è. */
fun accountBase(id: String): String = if (isAccountId(id)) id.substringBefore(":@") else id

/** Chiave isolata per un account (cache, token rinnovati): «claude» con «@2» → «claude:@2»; senza tag com'è. */
fun scopedKey(provider: String, tag: String?): String = if (tag == null) provider else "$provider:$tag"

/** «claude:five_hour» → «claude:@2:five_hour» (una chiave senza «:» diventa «chiave:@2»). */
fun accountWindowKey(key: String, n: Int): String {
    val i = key.indexOf(':')
    return if (i < 0) "$key:@$n" else key.substring(0, i) + ":@$n" + key.substring(i)
}

/** Le finestre lette per un account: chiave dell'account ed etichetta con il nome davanti; il servizio resta. */
fun accountWindows(ws: List<UsageWindow>, acc: ExtraAccount): List<UsageWindow> = ws.map {
    it.copy(provider = acc.service, key = accountWindowKey(it.key, acc.n), label = "${acc.name} · ${it.label}")
}

/** Di chi è una finestra: «claude:@2» per le chiavi di un account, altrimenti il servizio (w.provider). */
fun windowOwner(w: UsageWindow): String {
    val prefix = w.provider + ":@"
    if (!w.key.startsWith(prefix)) return w.provider
    val rest = w.key.substring(prefix.length)
    val candidate = accountId(w.provider, rest.substringBefore(':').toIntOrNull() ?: return w.provider)
    return if (isAccountId(candidate) && w.key.startsWith("$candidate:")) candidate else w.provider
}

/** Vero se la finestra è del servizio o dell'account [serviceId] (il principale non possiede quelle degli account). */
fun ownsWindow(serviceId: String, w: UsageWindow): Boolean = windowOwner(w) == serviceId

/** «⚠ » se l'ultimo controllo di chi possiede la finestra ([windowOwner]) è fallito: l'errore del principale non segna gli account. */
fun errorMark(w: UsageWindow, errorKeys: Collection<String>): String = if (windowOwner(w) in errorKeys) "⚠ " else ""

/**
 * Vero se [key] (finestra, stato, avviso, misura dello storico) è dell'account in più [id]: «claude:@2» o
 * «claude:@2:…». Per un id di servizio sempre falso: togliere un account non tocca mai il principale.
 */
fun isAccountKey(key: String, id: String): Boolean = isAccountId(id) && (key == id || key.startsWith("$id:"))

/** [map] senza le chiavi dell'account in più [id] (stato, silenzi, errori): un numero riusato riparte da zero. */
fun <V> withoutAccount(map: Map<String, V>, id: String): Map<String, V> = map.filterKeys { !isAccountKey(it, id) }

/** I cookie del principale che non vanno mandati con la lettura di un account in più di Claude. */
private val CLAUDE_MAIN_COOKIES = setOf("sessionKey", "lastActiveOrg")

/**
 * Cookie per leggere Claude con un account in più senza scrivere nella WebView (D13): quelli della WebView
 * (es. Cloudflare) senza la sessione del principale, più il sessionKey dell'account ([credential], anche con
 * «sessionKey=» davanti). Così «Accedi» e le letture del principale non vedono mai la sessione dell'account.
 */
fun claudeAccountCookie(webViewCookies: String, credential: String): String {
    val key = credential.trim().removePrefix("sessionKey=").trim()
    val kept = webViewCookies.split(';').map { it.trim() }
        .filter { it.isNotEmpty() && it.substringBefore('=').trim() !in CLAUDE_MAIN_COOKIES }
    return (kept + "sessionKey=$key").joinToString("; ")
}

/** Testo per le preferenze: «claude:@2=Lavoro;codex:@2=Casa». */
fun encodeAccounts(list: List<ExtraAccount>): String =
    list.joinToString(";") { "${accountId(it.service, it.n)}=${it.name}" }

/**
 * Inverso di [encodeAccounts]: solo servizi conosciuti, n da 2 a MAX_ACCOUNTS, nomi validi
 * ([ExtraAccount.validName]); niente doppioni (stesso id, o stesso nome nello stesso servizio): vince il primo.
 */
fun decodeAccounts(text: String?): List<ExtraAccount> {
    if (text.isNullOrBlank()) return emptyList()
    val out = mutableListOf<ExtraAccount>()
    for (part in text.split(';')) {
        val eq = part.indexOf('=')
        if (eq <= 0) continue
        val id = part.substring(0, eq)
        val name = part.substring(eq + 1)
        if (!isAccountId(id) || !ExtraAccount.validName(name)) continue
        val service = accountBase(id)
        if (service !in PROVIDER_NAMES.keys) continue
        val acc = ExtraAccount(service, id.substringAfter(":@").toInt(), name)
        if (out.any { it.service == acc.service && (it.n == acc.n || it.name.equals(acc.name, ignoreCase = true)) }) continue
        out += acc
    }
    return out
}

/** Primo numero libero per un account in più di [service], o null se ci sono già MAX_ACCOUNTS account. */
fun nextAccountNumber(list: List<ExtraAccount>, service: String): Int? =
    (2..MAX_ACCOUNTS).firstOrNull { n -> list.none { it.service == service && it.n == n } }
