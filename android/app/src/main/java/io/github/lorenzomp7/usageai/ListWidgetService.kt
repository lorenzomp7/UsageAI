package io.github.lorenzomp7.usageai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import java.time.Instant
import kotlin.math.roundToInt

/**
 * Righe del widget «UsageAI · elenco» (mod. 24). La factory gira su un thread del binder: legge solo
 * lastWindows ed errors, mai credential(), che farebbe decifrare dal Keystore.
 */
class ListWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Factory(applicationContext)

    private class Factory(private val context: Context) : RemoteViewsFactory {
        private var rows: List<UsageWindow> = emptyList()
        private var errors: Set<String> = emptySet()
        private var now: Instant = Instant.now()

        override fun onCreate() {}

        override fun onDataSetChanged() {
            val store = Store(context)
            now = Instant.now()
            rows = listRows(store.lastWindows, now)
            errors = store.errors.keys
        }

        override fun onDestroy() {
            rows = emptyList()
        }

        override fun getCount(): Int = rows.size

        override fun getViewAt(position: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_list_row)
            val w = rows.getOrNull(position) ?: return views
            views.setTextViewText(R.id.row_label, (if (w.provider in errors) "⚠ " else "") + w.fullLabel)
            views.setTextViewText(R.id.row_value, pctLabel(w.utilization))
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
}
