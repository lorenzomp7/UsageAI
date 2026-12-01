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
