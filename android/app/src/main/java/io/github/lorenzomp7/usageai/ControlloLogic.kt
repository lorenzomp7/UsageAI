package io.github.lorenzomp7.usageai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/*
 * Rev. 6: logica pura del controllo dei consumi (UsageWorker.kt), senza Android, provata con JUnit.
 */

/** Errore e avviso di un servizio con la credenziale salvata ma non più decifrabile (rev. 6, A1). */
const val UNREADABLE_CREDENTIAL_TEXT = "La credenziale salvata non si può più leggere su questo telefono " +
    "(telefono nuovo o dati ripristinati): rifai l'accesso o incollala di nuovo."

/** Testo dell'errore di una credenziale non letta per un errore passeggero del Keystore (rev. 6, revisione). */
fun credentialReadFailedText(errorClass: String): String =
    "Credenziale non letta adesso (errore del Keystore: $errorClass): riprovo al prossimo controllo; " +
        "se continua, rifai l'accesso."

/**
 * Revisione N5: errore e avviso di una credenziale che non si legge da un po' (errori passeggeri del Keystore arrivati
 * al limite di controlli e tempo): non è «telefono nuovo o dati ripristinati».
 */
fun credentialStuckText(errorClass: String): String =
    "La credenziale salvata non si legge da un po' (errore del Keystore: $errorClass): rifai l'accesso o incollala di nuovo."

/** Esito della lettura di una credenziale salvata (Store.readCredential). */
sealed class CredentialRead {
    /** Niente di salvato. */
    object Missing : CredentialRead()
    data class Readable(val value: String) : CredentialRead()
    /** Salvata ma non decifrabile per sempre: chiave diversa (telefono nuovo, dati ripristinati) o dato rovinato. */
    object Unreadable : CredentialRead()
    /** Errore passeggero del Keystore: si riprova al prossimo controllo, senza avvisi. */
    data class Failed(val errorClass: String) : CredentialRead()
}

/** android.security.KeyStoreException.ERROR_KEY_CORRUPTED (API 33): la chiave salvata nel Keystore è rovinata. */
const val KEYSTORE_ERROR_KEY_CORRUPTED = 7

/**
 * Rev. 6 (revisione N1): vero se l'indicazione del Keystore (KeyStoreException della causa, da Android 13) dice
 * che la chiave è rovinata per sempre: codice ERROR_KEY_CORRUPTED e l'errore non è passeggero, non è del sistema e
 * non aspetta lo sblocco. «isTransientFailure() falso» da solo non basta: AOSP lo dà anche a SYSTEM_ERROR
 * (keystore2 che si riavvia), TOO_MANY_OPERATIONS e a ogni codice senza indicatori, che passano da soli.
 */
fun keystoreKeyCorrupted(transient: Boolean, systemError: Boolean, needsAuth: Boolean, code: Int): Boolean =
    !transient && !systemError && !needsAuth && code == KEYSTORE_ERROR_KEY_CORRUPTED

/**
 * Vero per gli errori di decifratura che non passano da soli (rev. 6, revisione):
 * - tag GCM sbagliato (AEADBadTagException: chiave diversa, telefono nuovo) o padding non valido (BadPaddingException);
 * - dato salvato rovinato o in un formato non valido (IllegalArgumentException: Base64, IV mancante);
 * - configurazione del dispositivo (NoSuchAlgorithmException, NoSuchPaddingException, InvalidAlgorithmParameterException);
 * - chiave invalidata (KeyPermanentlyInvalidatedException di Android, riconosciuta per nome: questo file è puro);
 *   la riconosce solo quando nasce in cipher.init: in getEntry AOSP la trasforma in UnrecoverableKeyException senza
 *   causa, che passa per il limite come gli altri errori del Keystore;
 * - [keyCorrupted]: il Keystore dice che la chiave è rovinata ([keystoreKeyCorrupted]).
 * Gli altri sono passeggeri fino al limite (CREDENTIAL_FAIL_LIMIT e CREDENTIAL_FAIL_MIN_MS): IllegalBlockSizeException,
 * UnrecoverableKeyException e InvalidKeyException semplice il Keystore le lancia anche per errori temporanei.
 */
fun isPermanentDecryptError(e: Throwable, keyCorrupted: Boolean = false): Boolean =
    e is javax.crypto.BadPaddingException || e is IllegalArgumentException ||
        e is java.security.NoSuchAlgorithmException || e is javax.crypto.NoSuchPaddingException ||
        e is java.security.InvalidAlgorithmParameterException || isKeyPermanentlyInvalidated(e) || keyCorrupted

/** KeyPermanentlyInvalidatedException di Android (o una sua sottoclasse), riconosciuta per nome semplice. */
fun isKeyPermanentlyInvalidated(e: Throwable): Boolean =
    generateSequence<Class<*>>(e.javaClass) { it.superclass }.any { it.simpleName == "KeyPermanentlyInvalidatedException" }

/**
 * Legge [saved] (null = niente di salvato, senza decifrare) e classifica l'errore di [decrypt]; [keyCorrupted] dice
 * se per il Keystore la chiave è rovinata (vedi [isPermanentDecryptError]).
 */
inline fun readSavedCredential(saved: String?, keyCorrupted: (Throwable) -> Boolean = { false }, decrypt: (String) -> String): CredentialRead {
    if (saved == null) return CredentialRead.Missing
    return try {
        CredentialRead.Readable(decrypt(saved))
    } catch (e: Exception) {
        if (isPermanentDecryptError(e, keyCorrupted(e))) CredentialRead.Unreadable else CredentialRead.Failed(e.javaClass.simpleName)
    }
}

/**
 * Credenziali di un controllo: le leggibili (id, valore), le non decifrabili, quelle con un errore passeggero
 * (id, classe dell'errore) e le serie di errori passeggeri di fila da salvare ([streaks], solo gli id con una serie,
 * al massimo il limite, e [failSince], l'istante in ms del primo errore della serie). [stuck]: fra le non
 * decifrabili, quelle arrivate al limite di errori passeggeri, con la classe dell'ultimo errore (testo apposito).
 */
data class CredentialPlan(
    val readable: List<Pair<String, String>>,
    val unreadable: List<String>,
    val failed: List<Pair<String, String>> = emptyList(),
    val streaks: Map<String, Int> = emptyMap(),
    val failSince: Map<String, Long> = emptyMap(),
    val stuck: Map<String, String> = emptyMap(),
)

/** Controlli di fila con un errore passeggero dopo i quali la credenziale può valere come non leggibile. */
const val CREDENTIAL_FAIL_LIMIT = 3

/** Revisione N4: tempo minimo dal primo errore della serie prima di «non leggibile» (30 minuti). */
const val CREDENTIAL_FAIL_MIN_MS = 30 * 60 * 1000L

/**
 * Per ogni id: leggibile, non decifrabile, errore passeggero oppure assente (saltato). [failStreak] sono gli errori
 * passeggeri di fila dei controlli prima (Store.credentialFailStreaks) e [failSince] l'istante del primo
 * (Store.credentialFailSince). La credenziale vale come non leggibile quando la serie arriva a [limit] **e** sono
 * passati almeno [minMs] dal primo errore ([nowMs] = adesso): un errore che non passa (dato troncato, chiave che non
 * si carica) arriva una volta all'avviso di accesso invece di ripetere «riprovo» per sempre, ma tre «Aggiorna ora»
 * in un minuto non bastano (revisione N4: il controllo parte anche da widget, riquadro, scorciatoie e allarme).
 * Una lettura riuscita, una credenziale assente o non leggibile subito azzerano la serie e il suo istante.
 * Rev. 7 (M5, D47): tutti gli argomenti di stato sono obbligatori ([failStreak], [failSince], [nowMs]): con nowMs = 0
 * predefinito il limite di tempo non scattava mai. Restano predefiniti solo [limit] e [minMs].
 */
fun credentialPlan(ids: List<String>, read: (String) -> CredentialRead, failStreak: Map<String, Int>,
                   failSince: Map<String, Long>, nowMs: Long,
                   limit: Int = CREDENTIAL_FAIL_LIMIT, minMs: Long = CREDENTIAL_FAIL_MIN_MS): CredentialPlan {
    val readable = mutableListOf<Pair<String, String>>()
    val unreadable = mutableListOf<String>()
    val failed = mutableListOf<Pair<String, String>>()
    val streaks = mutableMapOf<String, Int>()
    val since = mutableMapOf<String, Long>()
    val stuck = mutableMapOf<String, String>()
    for (id in ids) {
        when (val r = read(id)) {
            CredentialRead.Missing -> {}
            is CredentialRead.Readable -> readable += id to r.value
            CredentialRead.Unreadable -> unreadable += id
            is CredentialRead.Failed -> {
                val prima = failStreak[id] ?: 0
                val n = minOf(prima + 1, limit)   // revisione N5: la serie non supera il limite
                // Primo errore della serie: adesso. Istante mancante (versione di prima) o nel futuro (orologio
                // tornato indietro): si riparte da adesso.
                val first = (if (prima == 0) null else failSince[id])?.takeIf { it <= nowMs } ?: nowMs
                streaks[id] = n
                since[id] = first
                if (n >= limit && nowMs - first >= minMs) {
                    unreadable += id
                    stuck[id] = r.errorClass
                } else {
                    failed += id to r.errorClass
                }
            }
        }
    }
    return CredentialPlan(readable, unreadable, failed, streaks, since, stuck)
}

/**
 * Esegue [blocco]; un errore (non un annullamento) va a [onError] con [nome] e dà null (rev. 6, A4). Dopo il
 * salvataggio dello stato ogni passo del controllo è protetto da solo: un errore non toglie gli altri.
 */
inline fun <T> passoProtetto(nome: String, onError: (String, Throwable) -> Unit, blocco: () -> T): T? =
    try { blocco() } catch (e: java.util.concurrent.CancellationException) { throw e } catch (e: Exception) { onError(nome, e); null }

/** Revisione N5: Toast quando la credenziale non si riesce a salvare (cifratura fallita anche dopo i tentativi). */
const val CREDENTIAL_SAVE_FAILED_TEXT = "Non riesco a salvare la credenziale: riprova."

/**
 * Revisione N5: salva una credenziale con [save] (Store.setCredential, che cifra): un errore (non un annullamento)
 * va a [onError] e dà falso, così la schermata mostra [CREDENTIAL_SAVE_FAILED_TEXT] invece di chiudersi.
 */
inline fun salvaCredenziale(save: () -> Unit, onError: (Throwable) -> Unit): Boolean =
    try { save(); true } catch (e: java.util.concurrent.CancellationException) { throw e } catch (e: Exception) { onError(e); false }

/**
 * Rev. 7 (M2, D43): come [salvaCredenziale], ma la cifratura gira su [io] e non si annulla: lanciata con
 * `CoroutineStart.UNDISPATCHED` dallo scope della schermata parte subito e finisce anche se la schermata si chiude.
 * [onError] e il codice dopo girano sul thread del chiamante, e solo se la schermata c'è ancora.
 */
suspend fun salvaCredenzialeSuIo(save: () -> Unit, io: CoroutineContext = Dispatchers.IO, onError: (Throwable) -> Unit): Boolean {
    var errore: Throwable? = null
    val ok = withContext(io + NonCancellable) { salvaCredenziale(save) { errore = it } }
    errore?.let(onError)
    return ok
}

/** Errori, servizi già avvisati e avvisi di accesso da mandare dopo le credenziali di un controllo. */
data class CredentialIssues(val errors: Map<String, String>, val warned: Set<String>, val notify: List<String>)

/**
 * Credenziali salvate ma non decifrabili (rev. 6, A1) o che non si leggono da un po' ([CredentialPlan.stuck], con il
 * loro testo): l'errore resta finché non si rifà l'accesso, l'avviso arriva
 * una volta sola ([warned], come per l'accesso scaduto; Store.setCredential e forgetAccount lo riattivano). Quelle
 * con un errore passeggero del Keystore hanno solo l'errore.
 */
fun credentialIssues(plan: CredentialPlan, warned: Set<String>, errors: Map<String, String>): CredentialIssues {
    val e = errors.toMutableMap()
    val w = warned.toMutableSet()
    val notify = mutableListOf<String>()
    for (id in plan.unreadable) {
        e[id] = plan.stuck[id]?.let(::credentialStuckText) ?: UNREADABLE_CREDENTIAL_TEXT   // revisione N5
        if (w.add(id)) notify += id
    }
    // Errore passeggero: un errore normale del controllo, senza avviso e senza toccare [warned].
    for ((id, errorClass) in plan.failed) e[id] = credentialReadFailedText(errorClass)
    return CredentialIssues(e, w, notify)
}

// ---------- rev. 6 (seconda revisione): chiave del Keystore rotta ----------

/**
 * Vero se la chiave delle credenziali è rotta e va rigenerata per poter cifrare di nuovo: non si carica
 * (UnrecoverableKeyException) o è stata invalidata (KeyPermanentlyInvalidatedException, per nome).
 */
fun shouldRegenerateKey(e: Throwable): Boolean = e is java.security.UnrecoverableKeyException || isKeyPermanentlyInvalidated(e)

/** Pausa fra i tentativi di cifratura con la chiave che non si carica (revisione N2): ms. */
const val KEY_RETRY_PAUSE_MS = 150L

/**
 * Esegue [op] (cifratura); con una chiave rotta ([shouldRegenerateKey]) aspetta un attimo ([pause]) e riprova una
 * volta, perché l'errore può essere passeggero (keystore2 che si riavvia). Se fallisce ancora e [allowRegenerate] è
 * vero chiama [regenerate] (cancella la chiave: la prossima si crea nuova) e riprova un'ultima volta; le altre
 * credenziali, cifrate con la chiave vecchia, diventano non leggibili con il loro avviso. [allowRegenerate] è vero
 * solo quando l'utente rifà l'accesso (Store.setCredential): il rinnovo di un token nel controllo
 * (Store.updateCredentialSe) ha appena caricato la chiave, quindi l'errore è quasi certamente passeggero e cancellarla
 * farebbe perdere tutte le altre credenziali (revisione N2). Gli altri errori risalgono subito.
 */
inline fun <T> withKeyRecovery(allowRegenerate: Boolean, op: () -> T, pause: () -> Unit = {}, regenerate: () -> Unit): T {
    try { return op() } catch (e: Exception) { if (!shouldRegenerateKey(e)) throw e }
    pause()
    try { return op() } catch (e: Exception) { if (!allowRegenerate || !shouldRegenerateKey(e)) throw e }
    pause()
    regenerate()
    return op()
}
