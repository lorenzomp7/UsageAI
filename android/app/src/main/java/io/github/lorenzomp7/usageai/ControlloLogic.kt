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
