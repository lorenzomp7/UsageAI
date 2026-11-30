package io.github.lorenzomp7.usageai

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.widget.RemoteViews
import java.time.Instant
import kotlin.math.roundToInt

/**
 * Widget 2×2 «UsageAI · servizio» (mod. 23): un solo servizio con anello percentuale.
 * Il servizio e la finestra si scelgono in RingWidgetConfigActivity; un tocco aggiorna.
 */
class RingWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) render(context, manager, id)
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        for (id in ids) RingConfig.remove(context, id)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_REFRESH) return
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        UsageWorker.runNow(context.applicationContext)
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
            // Solo la riga sotto: il resto resta com'è finché il controllo finisce (UsageWidget.updateAll).
            val views = RemoteViews(context.packageName, R.layout.widget_ring)
            views.setTextViewText(R.id.ring_sub, "Aggiorno…")
            AppWidgetManager.getInstance(context).partiallyUpdateAppWidget(id, views)
        }
    }

    companion object {
        const val ACTION_REFRESH = "io.github.lorenzomp7.usageai.RING_REFRESH"

        /** Ridisegna tutti i widget ad anello con gli ultimi dati salvati. */
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, RingWidget::class.java))
            for (id in ids) render(context, manager, id)
        }

        fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val store = Store(context)
            val now = Instant.now()
            val provider = RingConfig.provider(context, id)
            val views = RemoteViews(context.packageName, R.layout.widget_ring)
            val side = (96 * context.resources.displayMetrics.density).roundToInt().coerceIn(96, 320)

            if (provider == null) {
                // Widget non ancora configurato: il tocco apre la scelta del servizio.
                views.setTextViewText(R.id.ring_label, context.getString(R.string.app_name))
                views.setTextViewText(R.id.ring_value, "–")
                views.setTextViewText(R.id.ring_sub, "Tocca per scegliere")
                views.setImageViewBitmap(R.id.ring_image, ringBitmap(side, 0.0))
                views.setOnClickPendingIntent(R.id.ring_root, configureIntent(context, id))
                manager.updateAppWidget(id, views)
                return
            }

            val w = ringPick(provider, RingConfig.window(context, id), store.lastWindows, now)
            views.setTextViewText(R.id.ring_label, ringTitle(provider, w, store.errors))
            if (w == null) {
                views.setTextViewText(R.id.ring_value, "–")
                views.setTextViewText(R.id.ring_sub, "Tocca per aggiornare")
                views.setImageViewBitmap(R.id.ring_image, ringBitmap(side, 0.0))
            } else {
                views.setTextViewText(R.id.ring_value, "${w.utilization.roundToInt()}%")
                views.setTextViewText(R.id.ring_sub, ringSub(w, now))
                views.setImageViewBitmap(R.id.ring_image, ringBitmap(side, w.utilization))
            }
            views.setOnClickPendingIntent(R.id.ring_root, refreshIntent(context, id))
            manager.updateAppWidget(id, views)
        }

        /** Anello su Bitmap quadrata (lato ≤ 320 px per restare nel limite di memoria di RemoteViews). */
        private fun ringBitmap(side: Int, util: Double): Bitmap {
            val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val stroke = side * 0.11f
            val inset = stroke / 2f + 1f
            val rect = RectF(inset, inset, side - inset, side - inset)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = stroke
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = 0x33FFFFFF
            canvas.drawArc(rect, 0f, 360f, false, paint)
            val sweep = ringSweep(util)
            if (sweep > 0f) {
                paint.color = ringColor(util)
                canvas.drawArc(rect, -90f, sweep, false, paint)
            }
            return bmp
        }

        // requestCode e data diversi per ogni widget: gli extra non distinguono i PendingIntent.
        private fun refreshIntent(context: Context, id: Int): PendingIntent {
            val intent = Intent(context, RingWidget::class.java)
                .setAction(ACTION_REFRESH)
                .setData(Uri.parse("usageai://ring/$id"))
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            return PendingIntent.getBroadcast(
                context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        private fun configureIntent(context: Context, id: Int): PendingIntent {
            val intent = Intent(context, RingWidgetConfigActivity::class.java)
                .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
                .setData(Uri.parse("usageai://ring-config/$id"))
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return PendingIntent.getActivity(
                context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}

/** Configurazione dei widget ad anello, per appWidgetId, in preferenze separate da quelle di Store. */
object RingConfig {
    private const val PREFS = "usageai_widgets"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Servizio scelto, o null se il widget non è ancora configurato. */
    fun provider(context: Context, id: Int): String? = prefs(context).getString("ring_${id}_provider", null)

    /** Chiave della finestra scelta; vuota = la più critica. */
    fun window(context: Context, id: Int): String = prefs(context).getString("ring_${id}_window", null) ?: ""

    fun save(context: Context, id: Int, provider: String, windowKey: String) {
        prefs(context).edit()
            .putString("ring_${id}_provider", provider)
            .putString("ring_${id}_window", windowKey)
            .commit()
    }

    fun remove(context: Context, id: Int) {
        prefs(context).edit()
            .remove("ring_${id}_provider")
            .remove("ring_${id}_window")
            .apply()
    }
}
