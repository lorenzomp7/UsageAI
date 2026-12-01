package io.github.lorenzomp7.usageai

import android.content.Context
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Account in più per lo stesso servizio (mod. 20 e 60, D13). Logica pura in ContiLogic.kt.
 *
 * - L'elenco (servizio, numero, nome) sta in chiaro nelle preferenze «usageai» (chiave «accounts_extra»): i nomi
 *   non sono segreti. Le credenziali degli account stanno solo in Store (Keystore, «cred_claude:@2»).
 * - Ogni account legge con uno Store con il suo tag («@2»): cache e token rinnovati restano separati dal principale.
 * - Niente «Accedi» nella WebView: un sito ha un solo insieme di cookie, quindi un secondo accesso sostituirebbe
 *   quello del principale. Restano «Incolla» e «Codice».
 */
object ContiPrefs {
    private const val KEY = "accounts_extra"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("usageai", Context.MODE_PRIVATE)

    fun list(context: Context): List<ExtraAccount> = decodeAccounts(prefs(context).getString(KEY, null))

    fun save(context: Context, list: List<ExtraAccount>) {
        prefs(context).edit().putString(KEY, encodeAccounts(list)).apply()
    }
}

/** Un account in più visto come un servizio: id «claude:@2», nome «Claude · Lavoro», stessi indirizzi del servizio. */
class AccountService(val base: Service, val acc: ExtraAccount, private val context: Context) : Service(
    id = accountId(acc.service, acc.n),
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = base.pasteLabel,
    pasteHelp = base.pasteHelp,
    usagePage = base.usagePage,
) {
    override val name: String = "${base.name} · ${acc.name}"
    override val deviceLogin: DeviceLogin? get() = base.deviceLogin

    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        // «webview» vorrebbe dire i cookie del login nell'app, cioè quelli del principale.
        if (credential.trim() == WEBVIEW_LOGIN) throw AuthException("Per un account in più usa «Incolla» o «Codice».")
        val scopedStore = Store(context, "@${acc.n}")
        if (base.id != ClaudeService.id) return accountWindows(base.fetch(http, scopedStore, credential), acc)
        // Claude mette il sessionKey fra i cookie della WebView: dopo la lettura rimetto quello di prima, così
        // «Accedi» e le letture del principale non trovano la sessione di questo account.
        val before: String? = sessionKey(http.webViewCookies(CLAUDE_HOST))
        try {
            return accountWindows(base.fetch(http, scopedStore, credential), acc)
        } finally {
            withContext(NonCancellable) {
                runCatching {
                    if (sessionKey(http.webViewCookies(CLAUDE_HOST)) != before) {
                        http.setWebViewCookie(CLAUDE_HOST,
                            if (before != null) "sessionKey=$before; Domain=.claude.ai; Path=/; Secure"
                            else "sessionKey=; Domain=.claude.ai; Path=/; Secure; Max-Age=0")
                    }
                }
            }
        }
    }

    private fun sessionKey(cookies: String): String? = cookies.split(';').map { it.trim() }
        .firstOrNull { it.startsWith("sessionKey=") }?.substringAfter('=')?.takeIf { it.isNotEmpty() }

    private companion object {
        const val CLAUDE_HOST = "https://claude.ai"
    }
}

object Conti {
    /**
     * Gli account in più da controllare, uno per voce di [ContiPrefs], solo se il loro servizio esiste ed è acceso:
     * «Controlla Claude» spento ferma anche gli account di Claude (nella schermata stanno nella sua sezione).
     */
    fun servizi(context: Context): List<Service> {
        val store = Store(context)
        return ContiPrefs.list(context).mapNotNull { acc ->
            val base = SERVICES.firstOrNull { it.id == acc.service } ?: return@mapNotNull null
            if (!store.isEnabled(base.id)) null else AccountService(base, acc, context.applicationContext)
        }
    }
}
