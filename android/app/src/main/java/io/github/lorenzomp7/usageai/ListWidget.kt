package io.github.lorenzomp7.usageai

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.widget.RemoteViews
import java.time.Instant
import kotlin.math.roundToInt

/**
 * Widget «UsageAI · elenco» (mod. 24): tutte le finestre di tutti i servizi, dalla più critica, in un elenco
 * che scorre (ListWidgetService). Ridimensionabile; sotto i 115 dp di altezza mostra solo la riga più critica
 * (da Android 12 il launcher sceglie da solo fra i due layout, anche in orizzontale).
 * In alto l'ora dell'ultimo controllo e il pulsante aggiorna; un tocco su una riga apre la pagina del servizio.
 */
class ListWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) render(context, manager, id)
        @Suppress("DEPRECATION")
        manager.notifyAppWidgetViewDataChanged(ids, R.id.list_view)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle) {
        // Il widget è stato ridimensionato: forse cambia fra elenco e riga sola, e l'elenco va riletto.
        render(context, manager, id)
        @Suppress("DEPRECATION")
        manager.notifyAppWidgetViewDataChanged(intArrayOf(id), R.id.list_view)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_LIST_REFRESH) return
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        UsageWorker.runNow(context.applicationContext)
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
            // Ridisegno intero con la scritta di stato al posto dell'ora: un aggiornamento parziale non va bene
            // con i due layout per misura (Android 12+). Il prossimo render, a controllo finito, la toglie.
            val status = if (hasNetwork(context)) RingTexts.UPDATING else RingTexts.WAITING_NETWORK
            render(context, AppWidgetManager.getInstance(context), id, status)
        }
    }

    companion object {
        const val ACTION_LIST_REFRESH = "io.github.lorenzomp7.usageai.LIST_REFRESH"

        /** Ridisegna tutti i widget a elenco e fa rileggere le righe (dopo ogni controllo). */
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ListWidget::class.java))
            if (ids.isEmpty()) return
            for (id in ids) render(context, manager, id)
            @Suppress("DEPRECATION")
            manager.notifyAppWidgetViewDataChanged(ids, R.id.list_view)
        }

        /**
         * Fino ad Android 11: altezza dal launcher, in verticale MAX_HEIGHT e in orizzontale MIN_HEIGHT;
         * alcuni launcher danno 0, e allora si usa l'elenco.
         */
        private fun isCompact(context: Context, manager: AppWidgetManager, id: Int): Boolean {
            val options = manager.getAppWidgetOptions(id) ?: return false
            val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val key = if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT
            return listCompact(options.getInt(key))
        }

        /** [status] («Aggiorno…») prende il posto dell'ora dell'ultimo controllo fino al render successivo. */
        fun render(context: Context, manager: AppWidgetManager, id: Int, status: String? = null) {
            val views = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Il launcher usa il layout più grande che ci sta: sotto i 115 dp di altezza resta solo la riga
                // compatta (stessa soglia di listCompact), per ogni orientamento e misura.
                RemoteViews(mapOf(
                    SizeF(1f, 1f) to compactViews(context, id, status),
                    SizeF(1f, 115f) to listViews(context, id, status),
                ))
            } else if (isCompact(context, manager, id)) {
                compactViews(context, id, status)
            } else {
                listViews(context, id, status)
            }
            manager.updateAppWidget(id, views)
        }

        private fun listViews(context: Context, id: Int, status: String?): RemoteViews {
            val store = Store(context)
            val views = RemoteViews(context.packageName, R.layout.widget_list)
            views.setTextViewText(R.id.list_time, status ?: listHeader(store.lastCheck, store.errors.size))

            // data unico per widget: altrimenti widget diversi condividono la stessa factory.
            val service = Intent(context, ListWidgetService::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            service.data = Uri.parse(service.toUri(Intent.URI_INTENT_SCHEME))
            @Suppress("DEPRECATION")
            views.setRemoteAdapter(R.id.list_view, service)
            views.setEmptyView(R.id.list_view, R.id.list_empty)

            // Il tocco su una riga aggiunge servizio e data (fill-in): serve un template mutabile, che da Android 14
            // è permesso solo con un intent esplicito. Per questo passa da UsagePageActivity, esplicita e non esportata.
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val template = PendingIntent.getActivity(
                context, id, Intent(context, UsagePageActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or mutable,
            )
            views.setPendingIntentTemplate(R.id.list_view, template)
            views.setOnClickPendingIntent(R.id.list_refresh, refreshIntent(context, id))
            views.setOnClickPendingIntent(R.id.list_title, openAppIntent(context, id))
            // Elenco vuoto (nessun controllo ancora): il tocco apre l'app.
            views.setOnClickPendingIntent(R.id.list_empty, openAppIntent(context, id))
            return views
        }

        /** Widget basso: solo la riga più critica, con il pulsante aggiorna. */
        private fun compactViews(context: Context, id: Int, status: String?): RemoteViews {
            val store = Store(context)
            val now = Instant.now()
            val views = RemoteViews(context.packageName, R.layout.widget_list_small)
            val w = listRows(store.lastWindows, now).firstOrNull()
            if (w == null) {
                views.setTextViewText(R.id.small_label, context.getString(R.string.app_name))
                views.setTextViewText(R.id.small_value, "")
                views.setProgressBar(R.id.small_bar, 100, 0, false)
                views.setTextViewText(R.id.small_sub, status ?: "${listHeader(store.lastCheck, store.errors.size)} · nessun dato")
                views.setOnClickPendingIntent(R.id.small_root, openAppIntent(context, id))
            } else {
                views.setTextViewText(R.id.small_label, errorMark(w, store.errors.keys) + w.fullLabel)   // rev. 6 A5: chi possiede la riga
                views.setTextViewText(R.id.small_value, pctLabel(w.utilization))
                views.setProgressBar(R.id.small_bar, 100, w.utilization.roundToInt().coerceIn(0, 100), false)
                views.setTextViewText(R.id.small_sub, status ?: listRowSub(w, now))
                views.setOnClickPendingIntent(R.id.small_root, pageIntent(context, id, w.provider))
            }
            views.setOnClickPendingIntent(R.id.small_refresh, refreshIntent(context, id))
            return views
        }

        // requestCode e data diversi per ogni widget: gli extra non distinguono i PendingIntent.
        private fun refreshIntent(context: Context, id: Int): PendingIntent {
            val intent = Intent(context, ListWidget::class.java)
                .setAction(ACTION_LIST_REFRESH)
                .setData(Uri.parse("usageai://list/$id"))
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            return PendingIntent.getBroadcast(
                context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        private fun openAppIntent(context: Context, id: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).setData(Uri.parse("usageai://list-open/$id"))
            return PendingIntent.getActivity(
                context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        /** Pagina del servizio per la riga sola del layout compatto (immutabile: niente fill-in). */
        private fun pageIntent(context: Context, id: Int, provider: String): PendingIntent {
            val intent = Intent(context, UsagePageActivity::class.java)
                .setData(Uri.parse("usageai://page/$provider/$id"))
                .putExtra(UsagePageActivity.EXTRA_PROVIDER, provider)
            return PendingIntent.getActivity(
                context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}
