package io.github.lorenzomp7.usageai.wear

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.android.gms.wearable.DataItemBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.common.util.concurrent.ListenableFuture
import java.time.Instant
import java.time.ZoneId

/**
 * Mod. 30: il riquadro (tile) «UsageAI» dell'orologio, con le 3 finestre più critiche mandate dal telefono.
 * Solo testo, compatto per il cerchio degli orologi piccoli: un titolo, per ogni servizio il nome su una riga e
 * «82% · 1 h 05» sotto (colorati secondo la percentuale), una riga corta in fondo con l'ora dei dati.
 * Nessuna immagine, nessun clic, nessuna rete. Si ridisegna quando arrivano dati nuovi (DatiOrologioService) e
 * comunque ogni 15 minuti, così «dati di N h fa» resta giusto anche senza invii.
 * Senza dati salvati legge una volta i DataItem già presenti (orologio installato dopo il telefono).
 * (Il nome non è UsageTileService: quello è il riquadro delle Impostazioni rapide del telefono.)
 */
class TileOrologioService : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        CallbackToFutureAdapter.getFuture<TileBuilders.Tile> { completer ->
            if (cercaNellaDataLayer(DatiOrologioPrefs.json(this), DatiOrologioPrefs.spento(this))) {
                leggiDataLayer { completer.set(tile()) }
            } else {
                completer.set(tile())
            }
            "usageai-riquadro"
        }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> =
        CallbackToFutureAdapter.getFuture<ResourceBuilders.Resources> { completer ->
            completer.set(ResourceBuilders.Resources.Builder().setVersion(RISORSE).build())
            "usageai-risorse"
        }

    /**
     * Una sola lettura dei DataItem /usageai/finestre già nella Data Layer, poi [fine] (sul thread principale).
     * Al massimo LETTURA_MS: dopo si disegna il riquadro com'è; se la lettura finisce più tardi e trova dati,
     * li salva e chiede di ridisegnare. Errori (per esempio Play Services non pronto): il riquadro resta senza dati.
     */
    private fun leggiDataLayer(fine: () -> Unit) {
        val handler = Handler(Looper.getMainLooper())
        var finito = false
        val chiudi = Runnable {
            if (!finito) {
                finito = true
                fine()
            }
        }
        handler.postDelayed(chiudi, LETTURA_MS)
        val task = runCatching {
            val uri: Uri = Uri.Builder().scheme("wear").path(DatiOrologioPrefs.PERCORSO).build()
            Wearable.getDataClient(this).getDataItems(uri)
        }.getOrNull()
        if (task == null) {
            handler.removeCallbacks(chiudi)
            chiudi.run()
            return
        }
        task.addOnCompleteListener { t ->
            handler.removeCallbacks(chiudi)
            val trovato: String? = if (t.isSuccessful) runCatching { jsonDaBuffer(t.result) }.getOrNull() else null
            val tardi: Boolean = finito
            if (trovato != null && cercaNellaDataLayer(DatiOrologioPrefs.json(this), DatiOrologioPrefs.spento(this))) {
                DatiOrologioPrefs.salva(this, trovato)
                if (tardi) runCatching { TileService.getUpdater(this).requestUpdate(TileOrologioService::class.java) }
            }
            chiudi.run()
        }
    }

    /** Il JSON più recente fra i DataItem trovati (uno per telefono collegato); il buffer va sempre rilasciato. */
    private fun jsonDaBuffer(buffer: DataItemBuffer?): String? {
        if (buffer == null) return null
        try {
            val jsons: List<String?> = buffer.map { item ->
                if (item.uri.path != DatiOrologioPrefs.PERCORSO) null
                else runCatching { DataMapItem.fromDataItem(item).dataMap.getString("json") }.getOrNull()
            }
            return jsonPiuRecente(jsons)
        } finally {
            buffer.release()
        }
    }

    private fun tile(): TileBuilders.Tile {
        val now: Instant = Instant.now()
        val zone: ZoneId = ZoneId.systemDefault()
        val spento: Boolean = DatiOrologioPrefs.spento(this)
        val dati: DatiTile? = if (spento) null else leggiDatiTile(DatiOrologioPrefs.json(this))

        val col = LayoutElementBuilders.Column.Builder()
            .setWidth(DimensionBuilders.expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setPadding(
                        ModifiersBuilders.Padding.Builder()
                            .setStart(DimensionBuilders.dp(16f))
                            .setEnd(DimensionBuilders.dp(16f))
                            .build()
                    )
                    .build()
            )
        col.addContent(testo("UsageAI", 12f, GRIGIO, 1))
        col.addContent(spazio(3f))
        val messaggio: String? = messaggioTile(dati, spento)
        if (messaggio != null) {
            col.addContent(testo(messaggio, 13f, BIANCO, 2))
        } else if (dati != null) {
            dati.righe.forEachIndexed { i, r ->
                if (i > 0) col.addContent(spazio(3f))
                val colore: Int = coloreTile(r.pct)
                col.addContent(testo(r.nome, 12f, colore, 1))
                col.addContent(testo(valoreRigaTile(r, now, zone), 14f, colore, 1))
            }
        }
        piedeTile(dati, spento, now, zone)?.let {
            col.addContent(spazio(3f))
            col.addContent(testo(it, 11f, GRIGIO, 1))
        }

        val layout = LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.expand())
            .setHeight(DimensionBuilders.expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(col.build())
            .build()

        return TileBuilders.Tile.Builder()
            .setResourcesVersion(RISORSE)
            .setFreshnessIntervalMillis(AGGIORNA_MS)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout))
            .build()
    }

    /** Testo centrato al massimo su [righe] righe; quello che non ci sta finisce con «…». */
    private fun testo(s: String, sizeSp: Float, colore: Int, righe: Int): LayoutElementBuilders.Text =
        LayoutElementBuilders.Text.Builder()
            .setText(s)
            .setMaxLines(righe)
            .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
            .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(DimensionBuilders.sp(sizeSp))
                    .setColor(ColorBuilders.argb(colore))
                    .build()
            )
            .build()

    private fun spazio(dp: Float): LayoutElementBuilders.Spacer =
        LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(dp)).build()

    private companion object {
        const val RISORSE = "1"
        const val AGGIORNA_MS = 15 * 60_000L
        const val LETTURA_MS = 1_500L
        const val GRIGIO = 0xFFB0B0B0.toInt()
        const val BIANCO = 0xFFFFFFFF.toInt()
    }
}
