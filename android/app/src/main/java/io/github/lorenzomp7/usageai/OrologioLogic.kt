package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.Instant

/*
 * Mod. 30: logica pura dei dati per l'orologio Wear OS (niente android.*). Il telefono manda all'orologio, con la
 * Data Layer, solo le 3 finestre più critiche: nome breve, percentuale e reset. Mai credenziali, email, note o importi.
 * Il riquadro dell'orologio legge lo stesso contratto (TileLogic.kt del modulo wear).
 */

/** Una riga per l'orologio: «Claude 5 h», 82, reset (o null). */
data class RigaOrologio(val nome: String, val pct: Int, val reset: Instant?)

private const val OROLOGIO_NOME_MAX = 24
private const val OROLOGIO_ETICHETTA_MAX = 18
private val OROLOGIO_BREVI = mapOf("Sessione 5 ore" to "5 h", "Settimana" to "sett.", "Mese" to "mese")

/**
 * Etichetta breve, come riquadro.etichetta_breve di Windows: «Sessione 5 ore» → «5 h», «Settimana» → «sett.»,
 * «Mese» → «mese», «Finestra 3 ore» → «3 h», «Finestra 2 giorni» → «2 g»; le altre al massimo 18 caratteri con «…».
 * Per gli account in più («Lavoro · Sessione 5 ore») la parte prima di « · » resta e si accorcia solo l'ultima.
 */
fun orologioEtichetta(label: String): String {
    val i: Int = label.lastIndexOf(" · ")
    if (i >= 0) return label.substring(0, i + 3) + orologioEtichetta(label.substring(i + 3))
    OROLOGIO_BREVI[label]?.let { return it }
    val parti: List<String> = label.split(' ')
    if (parti.size == 3 && parti[0] == "Finestra" && parti[1].isNotEmpty() && parti[1].all { it in '0'..'9' } &&
        (parti[2] == "ore" || parti[2] == "giorni")
    ) {
        return "${parti[1]} ${if (parti[2] == "ore") "h" else "g"}"
    }
    return if (label.length <= OROLOGIO_ETICHETTA_MAX) label else label.take(OROLOGIO_ETICHETTA_MAX - 1) + "…"
}

/**
 * Le n finestre più critiche (stesso ordine del widget e del riquadro: criticalFirst, righe informative escluse),
 * con nome «Servizio etichetta» di al massimo 24 caratteri e percentuale da 0 a 999.
 */
fun orologioRighe(windows: List<UsageWindow>, now: Instant, n: Int = 3): List<RigaOrologio> =
    criticalFirst(windows, now).take(n.coerceAtLeast(0)).map { w ->
        val nome = "${PROVIDER_NAMES[w.provider] ?: w.provider} ${orologioEtichetta(w.label)}"
        RigaOrologio(
            nome = if (nome.length <= OROLOGIO_NOME_MAX) nome else nome.take(OROLOGIO_NOME_MAX - 1) + "…",
            pct = roundPct(w.utilization).coerceIn(0, 999),
            reset = w.resetsAt,
        )
    }

/**
 * Il JSON per l'orologio (contratto v1): {"v":1,"t":<epoch ms>,"righe":[{"n":"Claude 5 h","p":82,"r":<epoch s>}]}.
 * «r» manca quando la finestra non ha reset.
 */
fun orologioJson(windows: List<UsageWindow>, now: Instant): String = buildJsonObject {
    put("v", 1)
    put("t", now.toEpochMilli())
    putJsonArray("righe") {
        for (r in orologioRighe(windows, now)) {
            addJsonObject {
                put("n", r.nome)
                put("p", r.pct)
                r.reset?.let { put("r", it.epochSecond) }
            }
        }
    }
}.toString()

// ---------- invio e cancellazione senza corse con l'interruttore (revisione della mod. 30) ----------

/** Che cosa fare dopo un controllo o dopo «Salva». */
enum class AzioneOrologio { INVIA, CANCELLA, NIENTE }

/**
 * Acceso → invia. Spento con un dato forse ancora sull'orologio («mandato») → cancella (anche dopo un controllo:
 * così una cancellazione fallita si riprova). Spento senza nulla di mandato → niente: chi non accende mai l'invio
 * non chiama mai Play Services.
 */
fun azioneOrologio(acceso: Boolean, mandato: Boolean): AzioneOrologio = when {
    acceso -> AzioneOrologio.INVIA
    mandato -> AzioneOrologio.CANCELLA
    else -> AzioneOrologio.NIENTE
}

/**
 * L'«epoca» dell'interruttore: cresce di uno a ogni cambio (acceso ↔ spento) e resta uguale quando «Salva» lo
 * lascia com'è. Un invio o una cancellazione la leggono all'inizio e la riconfrontano quando servono.
 */
fun orologioNuovaEpoca(epoca: Long, primaAcceso: Boolean, oraAcceso: Boolean): Long =
    if (primaAcceso == oraAcceso) epoca else epoca + 1

/** Subito prima di putDataItem: si scrive solo se l'invio è ancora acceso e l'interruttore non è stato toccato. */
fun orologioPuoScrivere(acceso: Boolean, epocaInizio: Long, epocaOra: Long): Boolean = acceso && epocaInizio == epocaOra

/** Finita una scrittura (riuscita o no): se intanto l'invio è stato spento, il dato appena scritto va cancellato. */
fun orologioCancellaDopoScrittura(accesoOra: Boolean): Boolean = !accesoOra

/**
 * Finita una cancellazione riuscita: «mandato» torna falso solo se l'invio è ancora spento e l'interruttore non è
 * stato toccato. Se è stato riacceso (o spento e riacceso) un invio nuovo può essere già partito: «mandato» resta vero
 * e al massimo costa una cancellazione in più.
 */
fun orologioAzzeraMandato(accesoOra: Boolean, epocaInizio: Long, epocaOra: Long): Boolean =
    !accesoOra && epocaInizio == epocaOra

/** Lo stato dell'interruttore sul telefono (OrologioPrefs, file «usageai»). */
interface StatoOrologio {
    fun acceso(): Boolean
    fun epoca(): Long
    fun mandato(): Boolean
    fun setMandato(mandato: Boolean)
}

/** La Data Layer: operazioni asincrone, ognuna chiama fatto(true/false) quando finisce. */
interface CanaleOrologio {
    fun scrivi(json: String, t: Long, fatto: (Boolean) -> Unit)
    fun cancella(fatto: (Boolean) -> Unit)
}

/**
 * Invio all'orologio senza corse con l'interruttore (Orologio.kt la usa con le preferenze e la Data Layer veri):
 * - l'interruttore si ricontrolla subito prima della scrittura (acceso e stessa epoca della decisione);
 * - «mandato» diventa vero prima della scrittura, così uno spegnimento contemporaneo cancella;
 * - una scrittura che finisce dopo lo spegnimento rimette «mandato» e cancella: sull'orologio non restano dati
 *   (e se quella cancellazione fallisce si riprova al controllo dopo);
 * - una cancellazione azzera «mandato» solo se nel frattempo l'invio non è stato riacceso.
 */
class InvioOrologio(private val stato: StatoOrologio, private val canale: CanaleOrologio) {

    /** Dopo un controllo o dopo «Salva». */
    fun dopo(windows: List<UsageWindow>, now: Instant) {
        val epoca: Long = stato.epoca()
        when (azioneOrologio(stato.acceso(), stato.mandato())) {
            AzioneOrologio.INVIA -> invia(windows, now, epoca)
            AzioneOrologio.CANCELLA -> cancella()
            AzioneOrologio.NIENTE -> Unit
        }
    }

    /** [epocaInizio]: l'epoca letta quando si è deciso di inviare. */
    fun invia(windows: List<UsageWindow>, now: Instant, epocaInizio: Long) {
        val json: String = orologioJson(windows, now)
        if (!orologioPuoScrivere(stato.acceso(), epocaInizio, stato.epoca())) return
        stato.setMandato(true)
        canale.scrivi(json, now.toEpochMilli()) {
            if (orologioCancellaDopoScrittura(stato.acceso())) {
                stato.setMandato(true)   // una cancellazione finita prima può averlo azzerato: il dato ora c'è
                cancella()
            }
        }
    }

    fun cancella() {
        val epocaInizio: Long = stato.epoca()
        canale.cancella { ok ->
            if (ok && orologioAzzeraMandato(stato.acceso(), epocaInizio, stato.epoca())) stato.setMandato(false)
        }
    }
}
