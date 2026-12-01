package io.github.lorenzomp7.usageai

import android.content.Context

/**
 * Account in più per lo stesso servizio (mod. 20 e 60, D13). Logica pura in ContiLogic.kt.
 *
 * - L'elenco (servizio, numero, nome) sta in chiaro nelle preferenze «usageai» (chiave «accounts_extra»): i nomi
 *   non sono segreti. Le credenziali degli account stanno solo in Store (Keystore, «cred_claude:@2»).
 * - Ogni account legge con uno Store con il suo tag («@2»): cache e token rinnovati restano separati dal principale.
 * - Niente «Accedi» nella WebView: un sito ha un solo insieme di cookie, quindi un secondo accesso sostituirebbe
 *   quello del principale. Restano «Incolla» e «Codice». Per lo stesso motivo un account di Claude non scrive mai
 *   il suo sessionKey nella WebView (ClaudeService.fetchAccount, claudeAccountCookie).
 * - «Togli» dimentica anche stato, storico, notifiche e avvisi in coda dell'account (UsageChecker.forgetAccount):
 *   un account aggiunto dopo con lo stesso numero riparte da zero.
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
        // Claude: il sessionKey dell'account va solo nell'intestazione della richiesta, mai fra i cookie della
        // WebView (condivisi con «Accedi» e con il principale): niente corse con LoginActivity.
        if (base.id == ClaudeService.id) return accountWindows(ClaudeService.fetchAccount(http, scopedStore, credential), acc)
        return accountWindows(base.fetch(http, scopedStore, credential), acc)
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
