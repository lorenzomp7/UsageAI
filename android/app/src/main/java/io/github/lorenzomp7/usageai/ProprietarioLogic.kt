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
