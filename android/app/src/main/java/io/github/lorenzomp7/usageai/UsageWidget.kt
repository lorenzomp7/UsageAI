package io.github.lorenzomp7.usageai

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/** Widget per la Home: per ogni servizio la finestra più critica (fino a 4 righe, la più critica in alto). */
class UsageWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context, manager, ids)
    }

    /** Mod. 40: il widget ha cambiato dimensione: la barra si ridisegna alla nuova larghezza. */
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: android.os.Bundle) {
        super.onAppWidgetOptionsChanged(context, manager, appWidgetId, newOptions)
        render(context, manager, intArrayOf(appWidgetId))
    }

    companion object {
        private val ROWS = listOf(
            intArrayOf(R.id.w_row1, R.id.w_label1, R.id.w_value1, R.id.w_bar1, R.id.w_sub1),
            intArrayOf(R.id.w_row2, R.id.w_label2, R.id.w_value2, R.id.w_bar2, R.id.w_sub2),
            intArrayOf(R.id.w_row3, R.id.w_label3, R.id.w_value3, R.id.w_bar3, R.id.w_sub3),
            intArrayOf(R.id.w_row4, R.id.w_label4, R.id.w_value4, R.id.w_bar4, R.id.w_sub4),
        )

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, UsageWidget::class.java))
            if (ids.isNotEmpty()) render(context, manager, ids)
            RingWidget.updateAll(context)   // mod. 23
            MultiWidget.updateAll(context)   // mod. 62 e 63
            ListWidget.updateAll(context)    // mod. 24
        }

        /** La finestra più critica di ogni servizio (mod. 6), in ordine di criticità; al massimo 4. */
        fun headline(windows: List<UsageWindow>, now: Instant = Instant.now()): List<UsageWindow> {
            val perProvider: List<UsageWindow> = windows.filter { !it.isInfo }.groupBy { it.provider }.values
                .mapNotNull { group -> mostCritical(group, now) }
            return criticalFirst(perProvider, now).take(ROWS.size)
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            // Mod. 40: ogni widget ha la sua larghezza, quindi la sua barra.
            if (ids.size > 1) {
                ids.forEach { render(context, manager, intArrayOf(it)) }
                return
            }
            val store = Store(context)
            val now = Instant.now()
            val shown = headline(store.lastWindows, now)
            val errors = store.errors
            val state = store.state

            val views = RemoteViews(context.packageName, R.layout.widget_usage)
            // mod. 40: la barra come Bitmap alla dimensione vera (larghezza del widget meno il padding, alta 6 dp),
            // così il segno tratteggiato non sbiadisce sugli schermi a bassa densità. In verticale la larghezza del
            // widget è MIN_WIDTH, in orizzontale MAX_WIDTH.
            val density: Float = context.resources.displayMetrics.density
            val landscape: Boolean = context.resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val widthKey: String = if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH
            val widthDp: Int = ids.maxOfOrNull { manager.getAppWidgetOptions(it).getInt(widthKey, 0) }?.takeIf { it > 0 } ?: 250
            val barW: Int = ((widthDp - 24) * density).toInt().coerceIn(100, 1600)
            val barH: Int = (6 * density).toInt().coerceAtLeast(4)
            ROWS.forEachIndexed { i, r ->
                val w = shown.getOrNull(i)
                if (w == null) {
                    views.setViewVisibility(r[0], View.GONE)
                    return@forEachIndexed
                }
                views.setViewVisibility(r[0], View.VISIBLE)
                views.setTextViewText(r[1], ServiceStatusUi.widgetLabel(context, (if (w.provider in errors) "⚠ " else "") + w.fullLabel, w.provider))   // mod. 8
                views.setTextViewText(r[2], "${w.utilization.roundToInt()}%")
                val marker: Double? = paceMarker(w, now)
                views.setImageViewBitmap(r[3], paceBarBitmap(barW, barH, w.utilization, marker))   // mod. 40
                views.setContentDescription(r[3], BarParts.describe(w.utilization, marker))
                val stale: String? = if (windowHasError(w, errors.keys)) staleDataText(w.fetchedAt, now, 2 * CHECK_INTERVAL_MS) else null   // mod. 7
                views.setTextViewText(r[4], (stale?.let { "$it · " } ?: "") + widgetSubtitle(w, state[w.key], now))
            }
            views.setViewVisibility(R.id.w_empty, if (shown.isEmpty()) View.VISIBLE else View.GONE)

            val footer = if (store.lastCheck > 0) {
                val t = Instant.ofEpochMilli(store.lastCheck).atZone(ZoneId.systemDefault())
                val base = "Aggiornato alle %02d:%02d".format(t.hour, t.minute)
                if (errors.isNotEmpty()) "$base · ${errors.size} con errori" else base
            } else "Tocca per aprire"
            views.setTextViewText(R.id.w_footer, footer)

            val open = PendingIntent.getActivity(
                context, 1, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.w_root, open)
            manager.updateAppWidget(ids, views)
        }
    }
}
