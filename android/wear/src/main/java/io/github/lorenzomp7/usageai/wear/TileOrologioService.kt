package io.github.lorenzomp7.usageai.wear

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
import com.google.common.util.concurrent.ListenableFuture
import java.time.Instant
import java.time.ZoneId

/**
 * Mod. 30: il riquadro (tile) «UsageAI» dell'orologio, con le 3 finestre più critiche mandate dal telefono.
 * Solo testo: un titolo, fino a tre righe colorate secondo la percentuale e una riga in fondo con l'ora dei dati.
 * Nessuna immagine, nessun clic, nessuna rete. Si ridisegna quando arrivano dati nuovi (DatiOrologioService) e
 * comunque ogni 15 minuti, così «dati di N h fa» resta giusto anche senza invii.
 * (Il nome non è UsageTileService: quello è il riquadro delle Impostazioni rapide del telefono.)
 */
class TileOrologioService : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        CallbackToFutureAdapter.getFuture<TileBuilders.Tile> { completer ->
            completer.set(tile())
            "usageai-riquadro"
        }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> =
        CallbackToFutureAdapter.getFuture<ResourceBuilders.Resources> { completer ->
            completer.set(ResourceBuilders.Resources.Builder().setVersion(RISORSE).build())
            "usageai-risorse"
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
        col.addContent(spazio(4f))
        if (dati != null) {
            if (dati.righe.isEmpty()) {
                col.addContent(testo("Nessuna finestra da mostrare", 13f, BIANCO, 2))
                col.addContent(spazio(2f))
            }
            for (r in dati.righe) {
                col.addContent(testo(testoRigaTile(r, now, zone), 14f, coloreTile(r.pct), 2))
                col.addContent(spazio(2f))
            }
        }
        col.addContent(spazio(2f))
        col.addContent(testo(piedeTile(dati, spento, now, zone), 11f, GRIGIO, 2))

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

    private fun testo(s: String, sizeSp: Float, colore: Int, righe: Int): LayoutElementBuilders.Text =
        LayoutElementBuilders.Text.Builder()
            .setText(s)
            .setMaxLines(righe)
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
        const val GRIGIO = 0xFFB0B0B0.toInt()
        const val BIANCO = 0xFFFFFFFF.toInt()
    }
}
