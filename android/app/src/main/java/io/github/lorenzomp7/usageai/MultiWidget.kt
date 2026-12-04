package io.github.lorenzomp7.usageai

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import java.time.Instant

/**
 * Widget «UsageAI · più servizi» (mod. 62 e 63): da 1 a 4 servizi con anello, barra, numero grande o semaforo,
 * ridimensionabile (4×1, 4×2…). Aspetto e servizi si scelgono in MultiWidgetConfigActivity, per ogni widget.
 * Un tocco o il pulsante aggiorna, con una vibrazione breve.
 */
class MultiWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) render(context, manager, id)
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        for (id in ids) MultiConfig.remove(context, id)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle) {
        // Il widget è stato ridimensionato: griglia e Bitmap dipendono dalla misura.
        render(context, manager, id)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_MULTI_REFRESH) return
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        // Vibrazione breve (mod. 62) con la categoria «notifica», ammessa anche con l'app in background: segue
        // le impostazioni di vibrazione delle notifiche e «Non disturbare». L'aggiornamento parte comunque.
        runCatching {
            val vibrator = context.getSystemService(Vibrator::class.java)
            val effect = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator?.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
            }
        }
        UsageWorker.runNow(context.applicationContext)
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
            // Solo la scritta di stato: il disegno resta com'è finché il controllo finisce (UsageWidget.updateAll).
            val views = RemoteViews(context.packageName, R.layout.widget_multi)
            views.setViewVisibility(R.id.multi_status, View.VISIBLE)
            views.setTextViewText(R.id.multi_status, if (hasNetwork(context)) RingTexts.UPDATING else RingTexts.WAITING_NETWORK)
            AppWidgetManager.getInstance(context).partiallyUpdateAppWidget(id, views)
        }
    }

    companion object {
        const val ACTION_MULTI_REFRESH = "io.github.lorenzomp7.usageai.MULTI_REFRESH"

        /** Ridisegna tutti i widget «più servizi» con gli ultimi dati salvati. */
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, MultiWidget::class.java))
            for (id in ids) render(context, manager, id)
        }

        fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_multi)
            // Il launcher riapplica le azioni allo stesso layout: «Aggiorno…» va nascosto in ogni caso.
            views.setViewVisibility(R.id.multi_status, View.GONE)
            val spec = MultiConfig.spec(context, id)
            if (spec == null) {
                // Widget non ancora configurato: il tocco apre la scelta.
                showMessage(views, "${RingTexts.TO_CONFIGURE}\n${RingTexts.TAP_CHOOSE}")
                views.setOnClickPendingIntent(R.id.multi_root, configureIntent(context, id))
                views.setOnClickPendingIntent(R.id.multi_refresh, configureIntent(context, id))
                manager.updateAppWidget(id, views)
                return
            }

            val store = Store(context)
            val now = Instant.now()
            // Servizi configurati e accesi (senza decifrare le credenziali).
            // mod. 60: anche gli account in più («Claude · Lavoro»), con il loro nome
            val all = SERVICES + Conti.servizi(context)
            val active = all.filter { store.isEnabled(it.id) && store.hasCredential(it.id) }.map { it.id }.toSet()
            val slots = multiSlots(spec, store.lastWindows, active, now, all.associate { it.id to it.name })
            val refresh = refreshIntent(context, id)
            views.setOnClickPendingIntent(R.id.multi_root, refresh)
            views.setOnClickPendingIntent(R.id.multi_refresh, refresh)

            if (slots.isEmpty()) {
                // I più critici senza nessun dato (nessun controllo ancora fatto, o nessun servizio acceso).
                showMessage(views, "Nessun dato\n${RingTexts.TAP_REFRESH}")
                manager.updateAppWidget(id, views)
                return
            }

            // Misure in dp dell'area dell'immagine (in verticale: larghezza minima × altezza massima).
            val options = manager.getAppWidgetOptions(id)
            var wDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ?: 0
            var hDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) ?: 0
            if (wDp <= 0 || hDp <= 0) {
                wDp = DEFAULT_WIDTH_DP
                hDp = DEFAULT_HEIGHT_DP
            }
            // Tolgo il margine del layout (6 dp per lato) e la colonna del pulsante a destra (30 dp).
            val imgW = (wDp - 12 - 30).coerceAtLeast(1)
            val imgH = (hDp - 12).coerceAtLeast(1)
            val metrics = context.resources.displayMetrics
            val (pw, ph) = multiBitmapSize(imgW, imgH, metrics.density)
            // Testo minimo circa 10 sp (segue la scala dei caratteri), riportato ai px della Bitmap.
            val bitmapScale = pw / (imgW * metrics.density)
            val minTextPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, MIN_TEXT_SP, metrics) * bitmapScale
            val errors = store.errors.keys
            views.setViewVisibility(R.id.multi_image, View.VISIBLE)
            views.setViewVisibility(R.id.multi_message, View.GONE)
            views.setImageViewBitmap(R.id.multi_image, drawMulti(pw, ph, spec.look, slots, now, errors, minTextPx))
            views.setContentDescription(R.id.multi_image, describe(slots, errors, now))
            manager.updateAppWidget(id, views)
        }

        /** Il testo dentro la Bitmap non segue la scala dei caratteri: lo leggono i lettori di schermo da qui. */
        private fun describe(slots: List<MultiSlot>, errors: Set<String>, now: Instant): String = slots.joinToString("; ") { slot ->
            val (name, sub) = slotCaption(slot, now)
            val service = if (slotHasError(slot, errors)) "$name (errore all'ultimo controllo)" else name
            val w = slot.window
            if (w == null) "$service: $sub" else "$service, ${w.label}: ${pctLabel(w.utilization)}, reset $sub"
        }

        /** Al posto del disegno un messaggio («Da configurare», «Nessun dato»). */
        private fun showMessage(views: RemoteViews, text: String) {
            views.setViewVisibility(R.id.multi_image, View.GONE)
            views.setViewVisibility(R.id.multi_message, View.VISIBLE)
            views.setTextViewText(R.id.multi_message, text)
        }

        private const val DEFAULT_WIDTH_DP = 250
        private const val DEFAULT_HEIGHT_DP = 110
        private const val MIN_TEXT_SP = 10f

        // requestCode e data diversi per ogni widget: gli extra non distinguono i PendingIntent.
        private fun refreshIntent(context: Context, id: Int): PendingIntent {
            val intent = Intent(context, MultiWidget::class.java)
                .setAction(ACTION_MULTI_REFRESH)
                .setData(Uri.parse("usageai://multi/$id"))
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            return PendingIntent.getBroadcast(
                context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        private fun configureIntent(context: Context, id: Int): PendingIntent {
            val intent = Intent(context, MultiWidgetConfigActivity::class.java)
                .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
                .setData(Uri.parse("usageai://multi-config/$id"))
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return PendingIntent.getActivity(
                context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}

/** Configurazione dei widget «più servizi», per appWidgetId: chiave multi_<id>, valore encodeMultiSpec. */
object MultiConfig {
    private const val PREFS = "usageai_widgets"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Configurazione salvata, o null se il widget non è ancora configurato. */
    fun spec(context: Context, id: Int): MultiSpec? =
        prefs(context).getString("multi_$id", null)?.let { decodeMultiSpec(it) }

    fun save(context: Context, id: Int, spec: MultiSpec) {
        prefs(context).edit().putString("multi_$id", encodeMultiSpec(spec)).commit()
    }

    fun remove(context: Context, id: Int) {
        prefs(context).edit().remove("multi_$id").apply()
    }
}
