package io.github.lorenzomp7.usageai.wear

import android.content.ComponentName
import android.content.Context
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.WearableListenerService

/**
 * Mod. 30: dati del riquadro, salvati sull'orologio nel file «usageai_orologio». Solo il JSON mandato dal telefono
 * (nome breve, percentuale, reset) e il segno «invio spento»: nessuna credenziale.
 */
object DatiOrologioPrefs {
    /** Percorso del DataItem scritto dal telefono (Orologio.PATH nel modulo app). */
    const val PERCORSO = "/usageai/finestre"

    /** Un JSON più lungo di così non viene dal telefono (3 righe stanno in poche centinaia di byte). */
    private const val JSON_MAX = 8_000

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("usageai_orologio", Context.MODE_PRIVATE)

    fun json(context: Context): String? = prefs(context).getString("json", null)

    /** Vero quando il telefono ha cancellato il DataItem (interruttore spento). */
    fun spento(context: Context): Boolean = prefs(context).getBoolean("spento", false)

    /** Dati nuovi dal telefono: l'invio è acceso. */
    fun salva(context: Context, json: String?) {
        val ok: String? = json?.takeIf { it.length <= JSON_MAX }
        prefs(context).edit().putString("json", ok).putBoolean("spento", false).apply()
    }

    /** Il telefono ha spento l'invio: niente dati, il riquadro dice «Invio spento sul telefono». */
    fun spegni(context: Context) {
        prefs(context).edit().remove("json").putBoolean("spento", true).apply()
    }
}

/**
 * Mod. 30: riceve dalla Data Layer il DataItem /usageai/finestre del telefono (stesso applicationId, stessa firma),
 * lo salva e chiede all'orologio di ridisegnare il riquadro e la complicazione «UsageAI».
 */
class DatiOrologioService : WearableListenerService() {
    override fun onDataChanged(dataEvents: DataEventBuffer) {
        var cambiato = false
        for (event: DataEvent in dataEvents) {
            val item = event.dataItem
            if (item.uri.path != DatiOrologioPrefs.PERCORSO) continue
            when (event.type) {
                DataEvent.TYPE_CHANGED -> {
                    val json: String? = runCatching { DataMapItem.fromDataItem(item).dataMap.getString("json") }.getOrNull()
                    DatiOrologioPrefs.salva(this, json)
                    cambiato = true
                }
                DataEvent.TYPE_DELETED -> {
                    DatiOrologioPrefs.spegni(this)
                    cambiato = true
                }
            }
        }
        if (cambiato) {
            runCatching { TileService.getUpdater(this).requestUpdate(TileOrologioService::class.java) }
            // Sesta tornata (D32): anche la complicazione sul quadrante, solo quando arrivano dati (niente giri periodici).
            runCatching {
                ComplicationDataSourceUpdateRequester
                    .create(this, ComponentName(this, ComplicazioneOrologioService::class.java))
                    .requestUpdateAll()
            }
        }
    }
}
