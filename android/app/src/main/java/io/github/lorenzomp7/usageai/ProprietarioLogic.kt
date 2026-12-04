package io.github.lorenzomp7.usageai

import java.time.Instant

/*
 * Sesta tornata (rev. 6 A5, mod. 60, D31): logica pura per scegliere finestre ed errori per **proprietario**
 * (windowOwner, ContiLogic.kt) nei widget e nelle superfici. Niente Android: si prova con JUnit
 * (RevisioneSestaSuperficiTest).
 *
 * Un servizio scelto («claude») mostra solo l'account principale; un account in più («claude:@2») solo le sue
 * finestre. L'errore del principale non segna gli account, e viceversa.
 */

/** La finestra più critica di [owner]: «claude» = solo il principale, «claude:@2» = solo quell'account. */
fun mostCriticalOfOwner(owner: String, windows: List<UsageWindow>, now: Instant): UsageWindow? =
    mostCritical(windows.filter { windowOwner(it) == owner }, now)

/**
 * Nome da mostrare per un servizio o un account: «Claude», «Claude · Lavoro». Un account che non c'è più fra
 * [accounts] → «Claude (account tolto)»; un id sconosciuto resta com'è.
 */
fun ownerName(id: String, accounts: List<ExtraAccount>): String {
    if (!isAccountId(id)) return PROVIDER_NAMES[id] ?: id
    val base = accountBase(id)
    val service = PROVIDER_NAMES[base] ?: base
    val acc = accounts.firstOrNull { accountId(it.service, it.n) == id }
    return if (acc != null) "$service · ${acc.name}" else "$service (account tolto)"
}

/**
 * Il posto del widget «più servizi» è in errore se lo è chi possiede la sua finestra; senza finestra («nessun
 * dato», «servizio spento») se lo è il servizio o l'account scelto per quel posto.
 */
fun slotHasError(slot: MultiSlot, errors: Collection<String>): Boolean {
    val w = slot.window
    return if (w != null) windowOwner(w) in errors else slot.provider in errors
}

/**
 * Scelte del widget 2×2 (mod. 60), senza la voce «il più critico» (la aggiunge la schermata): ogni servizio di
 * [services] (id e nome, già filtrati per «acceso») con credenziale ([has]), e subito dopo i suoi account in più con
 * credenziale, per numero («Claude · Lavoro»). Un account compare anche se il suo principale non ha credenziale.
 */
fun ringChoices(
    services: List<Pair<String, String>>, accounts: List<ExtraAccount>, has: (String) -> Boolean,
): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    for ((id, name) in services) {
        if (has(id)) out += id to name
        for (acc in accounts.filter { it.service == id }.sortedBy { it.n }) {
            val accId = accountId(acc.service, acc.n)
            if (has(accId)) out += accId to "$name · ${acc.name}"
        }
    }
    return out
}

/**
 * Revisione B3, punto 5: vero se il widget 2×2 era legato all'account in più [provider] con il nome [savedName] e ora
 * quell'account ha un altro nome: tolto e riaggiunto con lo stesso numero («Lavoro» → «Cliente»), oppure rinominato
 * (con i soli dati del widget i due casi non si distinguono). Allora il widget chiede di scegliere di nuovo invece di
 * mostrare in silenzio un altro account. Falso per i servizi, per una configurazione senza nome salvato (di prima) e
 * per un account non più nella lista (lì manca la credenziale: «Non configurato»).
 */
fun ringAccountChanged(provider: String, savedName: String?, accounts: List<ExtraAccount>): Boolean {
    if (!isAccountId(provider) || savedName == null) return false
    val acc = accounts.firstOrNull { accountId(it.service, it.n) == provider } ?: return false
    return acc.name != savedName
}

/** Configurazione salvata di un widget 2×2 (RingConfig): servizio o account scelto e nome dell'account, se c'è. */
data class RingSaved(val widgetId: Int, val provider: String, val accountName: String?)

/** Le configurazioni dei widget 2×2 dalle chiavi di RingConfig («ring_<id>_provider», «ring_<id>_account»). */
fun ringSavedFromPrefs(all: Map<String, *>): List<RingSaved> =
    all.mapNotNull { (k, v) ->
        val id = Regex("""ring_(-?\d+)_provider""").matchEntire(k)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
        val provider = v as? String ?: return@mapNotNull null
        RingSaved(id, provider, all["ring_${id}_account"] as? String)
    }.sortedBy { it.widgetId }

/**
 * «Rinomina» di un account in più (MainActivity): i widget 2×2 legati a [accountId] con il nome di prima
 * ([oldName], o senza nome salvato, configurazione di prima) prendono il nome nuovo, così non dicono «Account
 * cambiato». Un widget che dice già «Account cambiato» (nome salvato diverso) resta com'è: lì l'account è un altro.
 */
fun ringWidgetsToRename(saved: List<RingSaved>, accountId: String, oldName: String): List<Int> =
    if (!isAccountId(accountId)) emptyList()
    else saved.filter { it.provider == accountId && (it.accountName == null || it.accountName == oldName) }.map { it.widgetId }

/**
 * «Togli» di un account in più (MainActivity): i widget 2×2 legati a [accountId]. La loro scelta si cancella, così
 * il widget torna a chiedere quale servizio mostrare (e un account aggiunto dopo con lo stesso numero non compare
 * al suo posto).
 */
fun ringWidgetsOfAccount(saved: List<RingSaved>, accountId: String): List<Int> =
    if (!isAccountId(accountId)) emptyList() else saved.filter { it.provider == accountId }.map { it.widgetId }
