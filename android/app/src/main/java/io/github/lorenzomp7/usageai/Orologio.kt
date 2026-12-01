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

    /** Cambiando l'interruttore cresce anche l'epoca (orologioNuovaEpoca): invii e cancellazioni in corso se ne accorgono. */
    @Synchronized
    fun setOn(context: Context, on: Boolean) {
        val p = prefs(context)
        val epoca: Long = orologioNuovaEpoca(p.getLong("wear_epoca", 0L), p.getBoolean("wear_on", false), on)
        p.edit().putBoolean("wear_on", on).putLong("wear_epoca", epoca).apply()
    }

    fun epoca(context: Context): Long = prefs(context).getLong("wear_epoca", 0L)

    /** Vero da prima di una scrittura: allo spegnimento c'è un DataItem da cancellare (altrimenti nessuna chiamata). */
    fun sent(context: Context): Boolean = prefs(context).getBoolean("wear_sent", false)

    fun setSent(context: Context, sent: Boolean) {
        prefs(context).edit().putBoolean("wear_sent", sent).apply()
    }
}

/**
 * Mod. 30: dopo ogni controllo, solo con l'interruttore acceso, scrive con la Data Layer il DataItem
 * /usageai/finestre con le 3 finestre più critiche (orologioJson: nome breve, %, reset). L'orologio lo riceve
 * solo se ha l'app UsageAI con lo stesso applicationId e la stessa firma. Mai acceso = nessuna chiamata a Play Services.
 * Le corse con l'interruttore (un controllo in corso mentre si spegne) le gestisce InvioOrologio (OrologioLogic.kt).
 * Un telefono senza Play Services (o senza l'app Wear OS) non ferma il controllo: una riga nel registro e basta.
 */
object Orologio {
    const val PATH = "/usageai/finestre"

    /** Dopo ogni controllo (UsageWorker): acceso → invia; spento con un dato forse rimasto → riprova a cancellarlo. */
    fun afterCheck(context: Context, windows: List<UsageWindow>, now: Instant) {
        invio(context).dopo(windows, now)
    }

    /**
     * Dopo «Salva» in «Barra di stato e automazioni»: acceso → invia subito; spento → cancella il dato all'orologio,
     * ma solo se era stato mandato (chi non l'ha mai acceso non chiama mai Play Services).
     */
    fun afterSave(context: Context, windows: List<UsageWindow>, now: Instant) {
        invio(context).dopo(windows, now)
    }

    private fun invio(context: Context): InvioOrologio {
        val app: Context = context.applicationContext
        return InvioOrologio(StatoPrefs(app), CanaleWearable(app))
    }

    private class StatoPrefs(private val app: Context) : StatoOrologio {
        override fun acceso(): Boolean = OrologioPrefs.on(app)
        override fun epoca(): Long = OrologioPrefs.epoca(app)
        override fun mandato(): Boolean = OrologioPrefs.sent(app)
        override fun setMandato(mandato: Boolean) = OrologioPrefs.setSent(app, mandato)
    }

    /** Errori: una riga nel registro e fatto(false); con una cancellazione fallita si riprova al prossimo controllo. */
    private class CanaleWearable(private val app: Context) : CanaleOrologio {
        override fun scrivi(json: String, t: Long, fatto: (Boolean) -> Unit) {
            val task = runCatching {
                val request = PutDataMapRequest.create(PATH).apply {
                    dataMap.putString("json", json)
                    dataMap.putLong("t", t)   // cambia a ogni invio: la Data Layer lo manda sempre
                }.asPutDataRequest().setUrgent()
                Wearable.getDataClient(app).putDataItem(request)
            }.onFailure { logError(app, it) }.getOrNull() ?: return fatto(false)
            task.addOnSuccessListener { fatto(true) }
                .addOnFailureListener { e -> logError(app, e); fatto(false) }
        }

        override fun cancella(fatto: (Boolean) -> Unit) {
            val task = runCatching {
                val uri: Uri = Uri.Builder().scheme("wear").path(PATH).build()
                Wearable.getDataClient(app).deleteDataItems(uri)
            }.onFailure { logError(app, it) }.getOrNull() ?: return fatto(false)
            task.addOnSuccessListener { fatto(true) }
                .addOnFailureListener { e -> logError(app, e); fatto(false) }
        }
    }

    private fun logError(context: Context, e: Throwable) {
        runCatching { DiagLog.internal(context, surfaceErrorLine(Instant.now(), "Orologio Wear OS", e.javaClass.simpleName)) }
    }
}
