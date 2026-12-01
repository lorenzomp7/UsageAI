package io.github.lorenzomp7.usageai

import android.content.Context
import android.net.Uri
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import java.time.Instant

/**
 * Mod. 30: invio all'orologio Wear OS (spento di default). Stesso file di Store («usageai»), chiave propria:
 * Store.kt non cambia. Nessuna credenziale qui.
 */
object OrologioPrefs {
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("usageai", Context.MODE_PRIVATE)

    fun on(context: Context): Boolean = prefs(context).getBoolean("wear_on", false)

    fun setOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("wear_on", on).apply()
    }

    /** Vero dopo un invio: allo spegnimento c'è un DataItem da cancellare (altrimenti nessuna chiamata). */
    fun sent(context: Context): Boolean = prefs(context).getBoolean("wear_sent", false)

    fun setSent(context: Context, sent: Boolean) {
        prefs(context).edit().putBoolean("wear_sent", sent).apply()
    }
}

/**
 * Mod. 30: dopo ogni controllo, solo con l'interruttore acceso, scrive con la Data Layer il DataItem
 * /usageai/finestre con le 3 finestre più critiche (orologioJson: nome breve, %, reset). L'orologio lo riceve
 * solo se ha l'app UsageAI con lo stesso applicationId e la stessa firma. Spento = nessuna chiamata a Play Services.
 * Un telefono senza Play Services (o senza l'app Wear OS) non ferma il controllo: una riga nel registro e basta.
 */
object Orologio {
    const val PATH = "/usageai/finestre"

    /** Dopo ogni controllo (UsageWorker): spento → niente. */
    fun afterCheck(context: Context, windows: List<UsageWindow>, now: Instant) {
        if (!OrologioPrefs.on(context)) return
        send(context, windows, now)
    }

    /**
     * Dopo «Salva» in «Barra di stato e automazioni»: acceso → invia subito; spento → cancella il dato all'orologio,
     * ma solo se prima era stato mandato (chi non l'ha mai acceso non chiama mai Play Services).
     */
    fun afterSave(context: Context, windows: List<UsageWindow>, now: Instant) {
        if (OrologioPrefs.on(context)) send(context, windows, now)
        else if (OrologioPrefs.sent(context)) delete(context)
    }

    private fun send(context: Context, windows: List<UsageWindow>, now: Instant) {
        val app: Context = context.applicationContext
        OrologioPrefs.setSent(app, true)
        runCatching {
            val request = PutDataMapRequest.create(PATH).apply {
                dataMap.putString("json", orologioJson(windows, now))
                dataMap.putLong("t", now.toEpochMilli())   // cambia a ogni invio: la Data Layer lo manda sempre
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(app).putDataItem(request)
                .addOnFailureListener { e -> logError(app, e) }
        }.onFailure { logError(app, it) }
    }

    private fun delete(context: Context) {
        val app: Context = context.applicationContext
        runCatching {
            val uri: Uri = Uri.Builder().scheme("wear").path(PATH).build()
            Wearable.getDataClient(app).deleteDataItems(uri)
                .addOnSuccessListener { OrologioPrefs.setSent(app, false) }   // con un errore si riprova al prossimo «Salva»
                .addOnFailureListener { e -> logError(app, e) }
        }.onFailure { logError(app, it) }
    }

    private fun logError(context: Context, e: Throwable) {
        runCatching { DiagLog.internal(context, surfaceErrorLine(Instant.now(), "Orologio Wear OS", e.javaClass.simpleName)) }
    }
}
