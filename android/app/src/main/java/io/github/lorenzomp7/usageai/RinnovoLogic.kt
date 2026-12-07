package io.github.lorenzomp7.usageai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/*
 * Rev. 6 (A2): logica pura del rinnovo dei token OAuth (Codex, Grok), senza Android, provata con JUnit.
 * Rev. 7 (M1, D41, D42): salvataggio del token rinnovato ritentato e, se fallisce ancora, token tenuto in memoria.
 */

/** Rev. 7 (D41): pause fra i tentativi di salvataggio del token rinnovato (3 tentativi in tutto). */
val TOKEN_SAVE_RETRY_PAUSES_MS: List<Long> = listOf(2_000L, 10_000L)

/**
 * Rev. 7 (D41): prova [salva]; se lancia, per ogni pausa di [pause] aspetta e riprova. Dà `null` se un tentativo è
 * riuscito, altrimenti l'ultimo errore. La cancellazione risale sempre. Le pause stanno fuori dal lock di Crypto:
 * ogni tentativo passa da updateCredential → encrypt, che prende e rilascia il lock da sé.
 */
suspend fun salvaConTentativi(pause: List<Long>, aspetta: suspend (Long) -> Unit, salva: () -> Unit): Throwable? {
    var ultimo: Throwable
    try {
        salva(); return null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ultimo = e
    }
    for (p in pause) {
        aspetta(p)
        try {
            salva(); return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ultimo = e
        }
    }
    return ultimo
}

/**
 * Rinnovo del token e salvataggio come un'unica operazione: annullare il controllo a metà (tocco sul widget,
 * schermata chiusa) non perde il token ruotato. Senza questo il refresh token vecchio è già consumato dal server e
 * quello nuovo andrebbe buttato: al controllo dopo «Accesso scaduto».
 *
 * Rev. 7 (M1, D41): il salvataggio si ritenta dopo 2 s e 10 s (dentro NonCancellable); se fallisce ancora il token si
 * usa lo stesso per il controllo in corso e [nonSalvato] lo riceve con l'ultimo errore, invece di farlo risalire.
 * D42: [nonSalvato] è obbligatorio.
 */
suspend fun <T> rinnovaSenzaAnnullare(
    rinnova: suspend () -> T,
    nonSalvato: (T, Throwable) -> Unit,
    pause: List<Long> = TOKEN_SAVE_RETRY_PAUSES_MS,
    aspetta: suspend (Long) -> Unit = { delay(it) },
    salva: (T) -> Unit,
): T = withContext(NonCancellable) {
    val t = rinnova()
    salvaConTentativi(pause, aspetta) { salva(t) }?.let { nonSalvato(t, it) }
    t
}

/**
 * Rev. 7 (M1, D41): token rinnovati ma non salvati, per id con l'account («codex», «codex:@2»): per ognuno la
 * credenziale salvata da cui è nato e il token nuovo. Vale solo finché sul telefono c'è ancora quella credenziale;
 * in una catena di rinnovi resta quella di partenza.
 */
open class TokenInSospeso {
    private val voci = ConcurrentHashMap<String, Pair<String, String>>()   // id → (salvata, nuova)

    /** Token [nuova] nato dalla credenziale [usata] (quella letta, o un token in sospeso di prima). */
    fun registra(id: String, usata: String, nuova: String) {
        voci.compute(id) { _, prima -> (if (prima != null && prima.second == usata) prima.first else usata) to nuova }
    }

    /** Il token in sospeso se la credenziale salvata è ancora [letta]; altrimenti dimentica la voce e dà null. */
    fun daUsare(id: String, letta: String): String? {
        var nuova: String? = null
        voci.computeIfPresent(id) { _, v -> if (v.first == letta) v.also { nuova = it.second } else null }
        return nuova
    }

    /** Token salvato: la voce non serve più. */
    fun salvato(id: String) { voci.remove(id) }

    fun contiene(id: String): Boolean = voci.containsKey(id)
}

/** Rev. 7 (D41): i token in sospeso, solo nella memoria del processo (se il processo muore si perdono). */
object TokenNonSalvati : TokenInSospeso()

/**
 * Rev. 7 (D41): credenziale da usare nel controllo di [id]. Con un token in sospeso valido prova **una volta** a
 * salvarlo: se riesce lo dimentica, se fallisce lo tiene; in tutti e due i casi dà il token nuovo. Senza, dà
 * [letta] e non salva niente. La cancellazione risale.
 */
fun usaTokenInSospeso(id: String, letta: String, sospesi: TokenInSospeso, salva: (String) -> Unit): String {
    val nuova = sospesi.daUsare(id, letta) ?: return letta
    try {
        salva(nuova)
        sospesi.salvato(id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // resta in sospeso: si riprova al controllo dopo
    }
    return nuova
}

/** Rev. 7 (D41): errore del servizio mentre il token rinnovato è solo in memoria. */
fun tokenNonSalvatoText(nome: String): String =
    "Token di $nome rinnovato ma non salvato (errore del Keystore): lo uso lo stesso e riprovo a salvarlo al " +
        "prossimo controllo. Se l'app si chiude prima, potrebbe servire rifare «Codice»."
