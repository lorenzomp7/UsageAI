package io.github.lorenzomp7.usageai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import java.time.Instant
import kotlin.math.roundToInt

/**
 * Righe del widget «UsageAI · elenco» (mod. 24). La factory gira su un thread del binder: legge solo
 * lastWindows ed errors, mai credential(), che farebbe decifrare dal Keystore. Mod. 61: legge anche lo storico
 * (una volta per aggiornamento) per il mini-grafico di ogni riga.
 */
class ListWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Factory(applicationContext)

    private class Factory(private val context: Context) : RemoteViewsFactory {
        private var rows: List<UsageWindow> = emptyList()
        private var errors: Set<String> = emptySet()
        private var now: Instant = Instant.now()
        private var sparks: Map<String, List<Pair<Long, Double>>> = emptyMap()   // mod. 61: chiave della finestra → punti

        override fun onCreate() {}

        override fun onDataSetChanged() {
            val store = Store(context)
            now = Instant.now()
            rows = listRows(store.lastWindows, now)
            errors = store.errors.keys
            val points = Storico.punti(context)   // mod. 61: gira già fuori dal thread principale
            sparks = rows.associate { it.key to sparkSeries(points, it, now) }.filterValues { it.isNotEmpty() }
        }

        override fun onDestroy() {
            rows = emptyList()
            sparks = emptyMap()
        }

        override fun getCount(): Int = rows.size

        override fun getViewAt(position: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_list_row)
            val w = rows.getOrNull(position) ?: return views
            views.setTextViewText(R.id.row_label, errorMark(w, errors) + w.fullLabel)   // mod. 20: l'errore di chi possiede la riga
            views.setTextViewText(R.id.row_value, pctLabel(w.utilization))
            val series = sparks[w.key]   // mod. 61
            if (series == null) {
                views.setViewVisibility(R.id.row_spark, View.GONE)
            } else {
                val density = context.resources.displayMetrics.density
                val (start, end) = sparkRange(series, w, now)
                views.setImageViewBitmap(R.id.row_spark, sparkBitmap((40 * density).roundToInt(), (12 * density).roundToInt(),
                    series, start, end, SPARK_COLOR, 1.5f * density))
                views.setViewVisibility(R.id.row_spark, View.VISIBLE)
            }
            views.setProgressBar(R.id.row_bar, 100, w.utilization.roundToInt().coerceIn(0, 100), false)
            views.setTextViewText(R.id.row_sub, listRowSub(w, now))
            // Si unisce al template di ListWidget (UsagePageActivity): data diversa per servizio.
            val fill = Intent()
                .putExtra(UsagePageActivity.EXTRA_PROVIDER, w.provider)
                .setData(Uri.parse("usageai://page/${w.provider}"))
            views.setOnClickFillInIntent(R.id.row_root, fill)
            return views
        }

        override fun getLoadingView(): RemoteViews? = null

        override fun getViewTypeCount(): Int = 1

        override fun getItemId(position: Int): Long = rows.getOrNull(position)?.key?.hashCode()?.toLong() ?: position.toLong()

        override fun hasStableIds(): Boolean = true
    }

    private companion object {
        const val SPARK_COLOR = 0xCCFFFFFF.toInt()   // come il testo della riga, sullo sfondo scuro del widget
    }
}
