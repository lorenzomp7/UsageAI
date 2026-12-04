package io.github.lorenzomp7.usageai.wear

import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.TimeRange
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationRequest

/**
 * Mod. 30, sesta tornata (D32): la complicazione «UsageAI» sul quadrante, con la percentuale del servizio più
 * critico (la prima riga che il telefono manda al riquadro). Tipi: RANGED_VALUE (anello da 0 a 100 con «82%» e il
 * nome breve) e SHORT_TEXT («82%» con il nome breve). Nessuna rete, nessun permesso: legge i dati salvati da
 * DatiOrologioService, che chiede di aggiornarla quando arrivano dati nuovi (UPDATE_PERIOD_SECONDS = 0 nel manifest:
 * nessun aggiornamento periodico, niente batteria in più). Invio spento o nessun dato: la complicazione è vuota; senza
 * invii nuovi si svuota da sola dopo 3 ore, o al reset della finestra se viene prima (Complicazione.validaFino).
 */
class ComplicazioneOrologioService : ComplicationDataSourceService() {

    override fun onComplicationRequest(
        request: ComplicationRequest,
        listener: ComplicationDataSourceService.ComplicationRequestListener,
    ) {
        val spento: Boolean = DatiOrologioPrefs.spento(this)
        // Un dato già scaduto (nessun invio dal telefono da 3 ore, o reset passato) diventa subito «nessun dato»,
        // senza dipendere da come il quadrante tratta la scadenza.
        val c: Complicazione? = runCatching {
            datiComplicazione(leggiDatiTile(DatiOrologioPrefs.json(this)), spento)?.takeIf { it.valida(java.time.Instant.now()) }
        }.getOrNull()
        listener.onComplicationData(dato(request.complicationType, c, conScadenza = true))
    }

    /**
     * Anteprima nella scelta delle complicazioni del quadrante: «Claude 42%». Tipo non nullo: va bene sia che la
     * libreria lo dichiari nullo sia che no (un override può restituire un sottotipo).
     */
    override fun getPreviewData(type: ComplicationType): ComplicationData =
        dato(type, datiComplicazione(DatiTile(java.time.Instant.EPOCH, listOf(RigaTile("Claude 5 h", 42, null))), false), conScadenza = false)

    /**
     * [conScadenza]: il dato vale fino a [Complicazione.validaFino] (revisione B3, punto 2): poi il quadrante lo tratta
     * come «nessun dato», senza giri periodici. L'anteprima non scade.
     */
    private fun dato(type: ComplicationType, c: Complicazione?, conScadenza: Boolean): ComplicationData {
        if (c == null) return NoDataComplicationData()
        val testo = PlainComplicationText.Builder(c.testo).build()
        val titolo = PlainComplicationText.Builder(c.titolo).build()
        val descrizione = PlainComplicationText.Builder(c.descrizione).build()
        val validita: TimeRange = if (conScadenza) TimeRange.before(c.validaFino) else TimeRange.ALWAYS
        return when (type) {
            ComplicationType.RANGED_VALUE ->
                RangedValueComplicationData.Builder(c.valoreAnello, 0f, 100f, descrizione)
                    .setText(testo)
                    .setTitle(titolo)
                    .setValidTimeRange(validita)
                    .build()
            ComplicationType.SHORT_TEXT ->
                ShortTextComplicationData.Builder(testo, descrizione)
                    .setTitle(titolo)
                    .setValidTimeRange(validita)
                    .build()
            else -> NoDataComplicationData()
        }
    }
}
