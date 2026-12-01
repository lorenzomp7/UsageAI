package io.github.lorenzomp7.usageai.wear

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.time.ZoneId

/*
 * Mod. 30: logica pura del riquadro «UsageAI» dell'orologio (niente android.*, provata con JUnit).
 * Il telefono manda il JSON v1 (OrologioLogic.kt del modulo app):
 *   {"v":1,"t":<epoch ms>,"righe":[{"n":"Claude 5 h","p":82,"r":<epoch s>}]}   («r» assente senza reset)
 * Solo nome breve, percentuale e reset: nessuna credenziale.
 */

/** Una riga del riquadro: nome breve del servizio e della finestra, percentuale, reset (o null). */
data class RigaTile(val nome: String, val pct: Int, val reset: Instant?)

/** I dati arrivati dal telefono: ora dell'invio e al massimo 3 righe, già nell'ordine «più critica prima». */
data class DatiTile(val aggiornato: Instant, val righe: List<RigaTile>)

private const val RIGHE_MAX = 3
private const val NOME_MAX = 40
private const val EPOCA_MAX_S = 32_503_680_000L   // 1/1/3000, come il limite delle date dell'app (D10)
private val GIORNI = listOf("lun", "mar", "mer", "gio", "ven", "sab", "dom")

/** Legge il JSON del telefono. Versione diversa da 1, JSON rotto o campi mancanti → null. Al massimo 3 righe. */
fun leggiDatiTile(json: String?): DatiTile? {
    if (json.isNullOrBlank()) return null
    val obj: JsonObject = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return null
    if ((obj["v"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull != 1) return null
    val t: Long = (obj["t"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: return null
    if (t <= 0 || t > EPOCA_MAX_S * 1000) return null
    val righe: JsonArray = obj["righe"] as? JsonArray ?: return null
    val out = ArrayList<RigaTile>()
    for (el in righe) {
        if (out.size >= RIGHE_MAX) break
        val r: JsonObject = el as? JsonObject ?: return null
        val n: String = (r["n"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: return null
        if (n.isEmpty()) return null
        val p: Int = (r["p"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return null
        val reset: Instant? = (r["r"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
            ?.takeIf { it in 1..EPOCA_MAX_S }?.let { Instant.ofEpochSecond(it) }
        out.add(RigaTile(if (n.length > NOME_MAX) n.take(NOME_MAX - 1) + "…" else n, p.coerceIn(0, 999), reset))
    }
    return DatiTile(Instant.ofEpochMilli(t), out)
}

/**
 * Il reset in breve, come riquadro.quando di Windows: «42 min», «1 h 05» entro un giorno, «ven 09:00» entro 6 giorni,
 * poi «05/12»; un reset già passato → «reset in corso»; nessun reset → null.
 */
fun quandoBreve(reset: Instant?, now: Instant, zone: ZoneId): String? {
    if (reset == null) return null
    val s: Long = reset.epochSecond - now.epochSecond
    if (s <= 0) return "reset in corso"
    val h: Long = s / 3600
    val m: Long = s % 3600 / 60
    if (h == 0L) return "$m min"
    if (h < 24) return "$h h ${m.toString().padStart(2, '0')}"
    val local = reset.atZone(zone)
    if (h < 24 * 6) {
        return "${GIORNI[local.dayOfWeek.value - 1]} ${local.hour.toString().padStart(2, '0')}:" +
            local.minute.toString().padStart(2, '0')
    }
    return "${local.dayOfMonth.toString().padStart(2, '0')}/${local.monthValue.toString().padStart(2, '0')}"
}

/**
 * Riquadro compatto (revisione della mod. 30), pensato per il cerchio degli orologi piccoli: per ogni servizio il
 * nome su una riga (con «…» se non ci sta) e sotto «82% · 1 h 05» su una riga; al massimo 3 servizi; in fondo una
 * sola riga corta. I messaggi più lunghi (invio spento, nessun dato) stanno al posto delle righe, dove il cerchio è largo.
 */

/** La riga sotto il nome: «82% · 1 h 05» (senza reset: «82%»). */
fun valoreRigaTile(r: RigaTile, now: Instant, zone: ZoneId): String {
    val parti = mutableListOf("${r.pct}%")
    quandoBreve(r.reset, now, zone)?.let { parti.add(it) }
    return parti.joinToString(" · ")
}

/** Il messaggio al posto delle righe (al massimo due righe di testo), oppure null quando ci sono righe da mostrare. */
fun messaggioTile(dati: DatiTile?, spento: Boolean): String? = when {
    spento -> "Invio spento sul telefono"
    dati == null -> "Accendi l'invio in UsageAI sul telefono"
    dati.righe.isEmpty() -> "Nessuna finestra da mostrare"
    else -> null
}

/**
 * Riga in fondo al riquadro, corta perché in fondo il cerchio è stretto: dati vecchi di più di un'ora
 * («dati di 2 h fa», oltre due giorni «dati di 3 g fa») oppure l'ora dell'ultimo invio («agg. 14:32»).
 * Invio spento o nessun dato → null (lo dice già il messaggio).
 */
fun piedeTile(dati: DatiTile?, spento: Boolean, now: Instant, zone: ZoneId): String? {
    if (spento || dati == null) return null
    val eta: Long = now.epochSecond - dati.aggiornato.epochSecond
    if (eta > 3600) {
        val ore: Long = eta / 3600
        return if (ore < 48) "dati di $ore h fa" else "dati di ${ore / 24} g fa"
    }
    val local = dati.aggiornato.atZone(zone)
    return "agg. ${local.hour.toString().padStart(2, '0')}:${local.minute.toString().padStart(2, '0')}"
}

/**
 * Vero quando il riquadro non ha dati validi e il telefono non ha spento l'invio: allora si leggono una volta i
 * DataItem già presenti nella Data Layer (orologio installato dopo che il telefono aveva già mandato i dati).
 */
fun cercaNellaDataLayer(json: String?, spento: Boolean): Boolean = !spento && leggiDatiTile(json) == null

/** Fra i JSON trovati nella Data Layer (uno per telefono collegato) il più recente valido, o null. */
fun jsonPiuRecente(jsons: List<String?>): String? =
    jsons.mapNotNull { j -> leggiDatiTile(j)?.let { j to it.aggiornato } }.maxByOrNull { it.second }?.first

/** Colore del testo di una riga (ARGB): dal 90% rosso, dal 75% arancione, altrimenti bianco. */
fun coloreTile(pct: Int): Int = when {
    pct >= 90 -> 0xFFE57373.toInt()
    pct >= 75 -> 0xFFFFB74D.toInt()
    else -> 0xFFFFFFFF.toInt()
}
