package io.github.lorenzomp7.usageai

/*
 * Rev. 6: logica pura del controllo dei consumi (UsageWorker.kt), senza Android, provata con JUnit.
 */

/** Errore e avviso di un servizio con la credenziale salvata ma non più decifrabile (rev. 6, A1). */
const val UNREADABLE_CREDENTIAL_TEXT = "La credenziale salvata non si può più leggere su questo telefono " +
    "(telefono nuovo o dati ripristinati): rifai l'accesso o incollala di nuovo."

/** Credenziali di un controllo: le leggibili (id, valore) e gli id salvati ma non decifrabili. */
data class CredentialPlan(val readable: List<Pair<String, String>>, val unreadable: List<String>)

/**
 * Per ogni id: credenziale leggibile, oppure salvata ma non decifrabile (la chiave del Keystore non c'è più, per
 * esempio su un telefono nuovo), oppure assente (saltato). Solo le salvate si decifrano.
 */
fun credentialPlan(ids: List<String>, has: (String) -> Boolean, read: (String) -> String?): CredentialPlan {
    val readable = mutableListOf<Pair<String, String>>()
    val unreadable = mutableListOf<String>()
    for (id in ids) {
        if (!has(id)) continue
        val value = read(id)
        if (value != null) readable += id to value else unreadable += id
    }
    return CredentialPlan(readable, unreadable)
}

/**
 * Esegue [blocco]; un errore (non un annullamento) va a [onError] con [nome] e dà null (rev. 6, A4). Dopo il
 * salvataggio dello stato ogni passo del controllo è protetto da solo: un errore non toglie gli altri.
 */
inline fun <T> passoProtetto(nome: String, onError: (String, Throwable) -> Unit, blocco: () -> T): T? =
    try { blocco() } catch (e: java.util.concurrent.CancellationException) { throw e } catch (e: Exception) { onError(nome, e); null }

/** Errori, servizi già avvisati e avvisi di accesso da mandare dopo le credenziali di un controllo. */
data class CredentialIssues(val errors: Map<String, String>, val warned: Set<String>, val notify: List<String>)

/**
 * Credenziali salvate ma non decifrabili (rev. 6, A1): l'errore resta finché non si rifà l'accesso, l'avviso arriva
 * una volta sola ([warned], come per l'accesso scaduto; Store.setCredential e forgetAccount lo riattivano).
 */
fun credentialIssues(plan: CredentialPlan, warned: Set<String>, errors: Map<String, String>): CredentialIssues {
    val e = errors.toMutableMap()
    val w = warned.toMutableSet()
    val notify = mutableListOf<String>()
    for (id in plan.unreadable) {
        e[id] = UNREADABLE_CREDENTIAL_TEXT
        if (w.add(id)) notify += id
    }
    return CredentialIssues(e, w, notify)
}
