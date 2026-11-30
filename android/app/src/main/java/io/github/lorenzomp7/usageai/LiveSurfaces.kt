package io.github.lorenzomp7.usageai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import java.time.Instant

/**
 * Impostazioni della notifica fissa (mod. 25), delle percentuali nella barra di stato (mod. 39) e di Tasker e
 * Automate (mod. 28). Stesso file di Store («usageai»), con chiavi proprie: Store.kt non cambia.
 * Nessuna credenziale qui.
 */
object BarraPrefs {
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("usageai", Context.MODE_PRIVATE)

    /** Notifica fissa con barra quando una sessione supera la soglia (spenta di default). */
    fun liveOn(context: Context): Boolean = prefs(context).getBoolean("live_on", false)

    /** Soglia della notifica fissa, da 1 a 100 (80 di default). */
    fun livePct(context: Context): Int = prefs(context).getInt("live_pct", 80).takeIf { it in 1..100 } ?: 80

    /** Percentuali accanto all'orologio (spente di default). */
    fun pinsOn(context: Context): Boolean = prefs(context).getBoolean("pins_on", false)

    /** Servizi fissati nella barra di stato, già ripuliti (al massimo 3). */
    fun pins(context: Context): List<String> = decodePins(prefs(context).getString("pins", ""))

    /** Valori a Tasker e Automate a ogni controllo, e condizione-plugin attiva (spenta di default). */
    fun taskerOn(context: Context): Boolean = prefs(context).getBoolean("tasker_on", false)

    fun save(context: Context, liveOn: Boolean, livePct: Int, pinsOn: Boolean, pins: List<String>, taskerOn: Boolean) {
        prefs(context).edit()
            .putBoolean("live_on", liveOn)
            .putInt("live_pct", livePct.coerceIn(1, 100))
            .putBoolean("pins_on", pinsOn)
            .putString("pins", encodePins(pins))
            .putBoolean("tasker_on", taskerOn)
            .apply()
    }
}

/** Notifica fissa (mod. 25), percentuali nella barra di stato (mod. 39) e Tasker (mod. 28), dopo ogni controllo. */
object LiveSurfaces {
    private const val CH_LIVE = "live"
    private const val LIVE_ID = 2525

    /** Extra di Notification per chiedere la promozione (Live Update). Sull'API 36 non ha ancora un nome pubblico
     *  né Builder.setRequestPromotedOngoing (arrivano con la 36.1): è lo stesso valore che scrivono loro e
     *  NotificationCompat. */
    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

    /** Dopo ogni controllo (UsageWorker) e dopo il salvataggio delle impostazioni (BarraStatoActivity). */
    fun afterCheck(context: Context, windows: List<UsageWindow>, now: Instant) {
        // Un problema di una sola superficie non deve fermare il controllo né le altre superfici.
        runCatching { updateLive(context, windows, now) }
    }

    /** Toglie notifica fissa e icone (tutto spento). */
    fun clearAll(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.cancel(LIVE_ID)
    }

    private fun canShow(context: Context): Boolean =
        Notifier.canNotify(context) && Store(context).notificationsEnabled

    private fun openApp(context: Context, requestCode: Int): PendingIntent = PendingIntent.getActivity(
        context, requestCode,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    // ---------- mod. 25: notifica fissa con barra ----------

    private fun updateLive(context: Context, windows: List<UsageWindow>, now: Instant) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val w: UsageWindow? = if (BarraPrefs.liveOn(context) && canShow(context)) livePick(windows, BarraPrefs.livePct(context), now) else null
        if (w == null) {
            nm.cancel(LIVE_ID)
            return
        }
        // IMPORTANCE_LOW: niente suono né vibrazione; non MIN, che esclude la promozione su Android 16.
        nm.createNotificationChannel(
            NotificationChannel(CH_LIVE, "Notifica fissa", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Sessione oltre la soglia: % e reset aggiornati a ogni controllo, senza suono" }
        )
        val p: Int = liveProgress(w.utilization)
        // Niente setColorized e niente viste personalizzate: sono requisiti della promozione.
        val b = Notification.Builder(context, CH_LIVE)
            .setSmallIcon(R.drawable.ic_stat_usage)
            .setContentTitle(liveTitle(w, now))
            .setContentText(liveText(w, now))
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(openApp(context, LIVE_ID))
        // Sparisce da sola al reset, anche senza un controllo.
        liveTimeoutMs(w, now)?.let { b.setTimeoutAfter(it) }
        if (Build.VERSION.SDK_INT >= 36) {
            // Android 16: barra di ProgressStyle (un solo segmento da 100) e richiesta di promozione.
            b.setStyle(
                Notification.ProgressStyle()
                    .setProgressSegments(listOf(Notification.ProgressStyle.Segment(100)))
                    .setProgress(p)
            )
            b.setShortCriticalText(pctLabel(w.utilization))
            b.addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
        } else {
            b.setProgress(100, p, false)
        }
        nm.notify(LIVE_ID, b.build())
    }
}
