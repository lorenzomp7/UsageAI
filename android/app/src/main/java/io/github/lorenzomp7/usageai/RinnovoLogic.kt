package io.github.lorenzomp7.usageai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/*
 * Rev. 6 (A2): logica pura del rinnovo dei token OAuth (Codex, Grok), senza Android, provata con JUnit.
 * Rev. 7 (M1, D41, D42): salvataggio del token rinnovato ritentato e, se fallisce ancora, token tenuto in memoria.
 */

/** Rev. 7 (D41): pause fra i tentativi di salvataggio del token rinnovato (3 tentativi in tutto). */
val TOKEN_SAVE_RETRY_PAUSES_MS: List<Long> = listOf(2_000L, 10_000L)

/**
 * Rev. 7 (D41): prova [salva]; se lancia, per ogni pausa di [pause] aspetta e riprova. Dà `null` se un tentativo è
 * riuscito, altrimenti l'ultimo errore. La cancellazione risale sempre. Le pause stanno fuori dal lock di Crypto:
 * ogni tentativo passa da updateCredentialSe → encrypt (solo se la credenziale salvata è ancora quella letta), che
 * prende e rilascia il lock da sé.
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
 * salvarlo con [salva] (updateCredentialSe: il testo scritto, null se la credenziale salvata è cambiata): se riesce
 * lo dimentica, se fallisce lo tiene; in tutti e due i casi dà il token nuovo. Senza, dà [letta] e non salva niente.
 * Mod. 67 (N8, D52): se intanto la credenziale salvata è cambiata o è stata tolta, la voce si toglie e
 * ApiException(ACCESSO_CAMBIATO_TEXT). La cancellazione risale.
 */
fun usaTokenInSospeso(id: String, letta: String, sospesi: TokenInSospeso, salva: (String) -> String?): String {
    val nuova = sospesi.daUsare(id, letta) ?: return letta
    val scritto = try {
        salva(nuova)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return nuova   // resta in sospeso: si riprova al controllo dopo
    }
    sospesi.salvato(id)   // salvato, oppure buttato perché la credenziale è cambiata: la voce non serve più
    return if (scritto != null) nuova else throw ApiException(ACCESSO_CAMBIATO_TEXT)
}

/** Rev. 7 (D41): errore del servizio mentre il token rinnovato è solo in memoria. */
fun tokenNonSalvatoText(nome: String): String =
    "Token di $nome rinnovato ma non salvato (errore del Keystore): lo uso lo stesso e riprovo a salvarlo al " +
        "prossimo controllo. Se l'app si chiude prima, potrebbe servire rifare «Codice»."

/**
 * Mod. 67 (N8, D52): errore del servizio quando il token rinnovato (o in sospeso) si butta perché nel frattempo
 * l'accesso è stato rifatto o tolto. Niente «rifai»: l'accesso è appena stato rifatto.
 */
const val ACCESSO_CAMBIATO_TEXT = "Accesso cambiato durante il controllo: aggiorno al prossimo controllo."

/**
 * Mod. 67 (N8, D52): rinnovo di Codex e Grok con tentativi e salvataggio sopra la credenziale letta dal controllo.
 * [scriviSe] è updateCredentialSe (il testo scritto, null se la credenziale salvata è cambiata o è stata tolta);
 * [testo] trasforma il token nella credenziale da salvare; [usata] è la credenziale usata dal controllo (letta o
 * token in sospeso) e [sid] l'id con l'account («codex», «codex:@2»). Se tutti i tentativi lanciano (Keystore) il
 * token si usa lo stesso e resta in sospeso (D41). Se il token si butta perché l'accesso è cambiato:
 * ApiException(ACCESSO_CAMBIATO_TEXT), così il controllo non mostra i dati dell'account vecchio. Il throw sta fuori
 * da rinnovaSenzaAnnullare: dentro varrebbe come un salvataggio fallito e si ritenterebbe.
 */
suspend fun <T> rinnovaESalvaSeInvariata(
    sid: String,
    usata: String,
    sospesi: TokenInSospeso,
    rinnova: suspend () -> T,
    testo: (T) -> String,
    pause: List<Long> = TOKEN_SAVE_RETRY_PAUSES_MS,
    aspetta: suspend (Long) -> Unit = { delay(it) },
    scriviSe: (String) -> String?,
): T {
    var buttato = false
    val nuovo = rinnovaSenzaAnnullare(rinnova, nonSalvato = { tok, _ -> sospesi.registra(sid, usata, testo(tok)) },
        pause = pause, aspetta = aspetta) {
        salvaRinnovato(sid, sospesi) { buttato = scriviSe(testo(it)) == null }
    }
    if (buttato) throw ApiException(ACCESSO_CAMBIATO_TEXT)
    return nuovo
}

/**
 * Revisione della rev. 7 (P1): scrive con [scrivi] il valore cifrato da [cifra] solo se il testo cifrato salvato
 * ([attuale]) è ancora [attesa], quello letto prima del rinnovo; dà il testo scritto, oppure null se la credenziale è
 * cambiata o non c'è più. Ogni setCredential cambia il testo cifrato (IV casuale): un «Codice» rifatto durante le
 * pause dei tentativi vince sul token rinnovato dall'accesso vecchio, che si butta senza errore. Il controllo finale e
 * la scrittura stanno sotto [lock], lo stesso della scrittura di setCredential; la cifratura fuori.
 */
inline fun aggiornaSeInvariata(lock: Any, attuale: () -> String?, attesa: String?, cifra: () -> String, scrivi: (String) -> Unit): String? {
    if (attesa == null || attuale() != attesa) return null   // cambiata o tolta: niente cifratura né errori
    val c = cifra()
    return synchronized(lock) { if (attuale() == attesa) c.also(scrivi) else null }
}

/**
 * Revisione della rev. 7 (P1): testo cifrato della credenziale di [id] («codex», «codex:@2») letto dal controllo
 * **prima** di decifrarla (UsageWorker), passato al servizio nel contesto della coroutine.
 */
class CredenzialeLetta(val id: String, val grezza: String?) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CredenzialeLetta>
}

/** Il testo cifrato letto dal controllo per [sid]; fuori dal controllo (o per un altro servizio) [rileggi]. */
suspend fun grezzaLetta(sid: String, rileggi: () -> String?): String? =
    coroutineContext[CredenzialeLetta]?.takeIf { it.id == sid }?.grezza ?: rileggi()

/**
 * Revisione della rev. 7 (P2): salvataggio del token rinnovato di [sid] con [scrivi] (updateCredentialSe). Se non
 * lancia (salvato, o buttato perché nel frattempo c'è un accesso nuovo) la voce in sospeso di [sid] è vecchia e si
 * toglie: niente più «rinnovato ma non salvato». Un errore risale e si ritenta (rinnovaSenzaAnnullare).
 */
inline fun salvaRinnovato(sid: String, sospesi: TokenInSospeso, scrivi: () -> Unit) {
    scrivi()
    sospesi.salvato(sid)
}
