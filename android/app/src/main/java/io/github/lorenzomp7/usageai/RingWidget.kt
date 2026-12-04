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
import android.graphics.Typeface
import android.net.Uri
import android.widget.RemoteViews
import java.time.Instant
import kotlin.math.roundToInt

/**
 * Widget 2×2 «UsageAI · servizio» (mod. 23): un solo servizio con anello percentuale, un account in più (mod. 60)
 * oppure il più critico fra tutti i servizi (mod. 63). Si sceglie in RingWidgetConfigActivity; un tocco aggiorna.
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
            views.setTextViewText(R.id.ring_sub, if (hasNetwork(context)) RingTexts.UPDATING else RingTexts.WAITING_NETWORK)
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
            val views = RemoteViews(context.packageName, R.layout.widget_ring)
            val side = (96 * context.resources.displayMetrics.density).roundToInt().coerceIn(96, 320)
            val provider = RingConfig.provider(context, id)

            if (provider == null) {
                // Widget non ancora configurato: il tocco apre la scelta del servizio.
                showMessage(context, views, id, side, context.getString(R.string.app_name), RingTexts.TO_CONFIGURE)
                manager.updateAppWidget(id, views)
                return
            }

            if (provider == RING_ANY) {
                // mod. 63: nessun servizio singolo da controllare; renderAny guarda i servizi configurati e accesi.
                renderAny(context, manager, views, id, side)
                return
            }

            val store = Store(context)
            // mod. 60: anche un account in più («claude:@2»): nome «Claude · Lavoro», acceso se lo è il suo servizio.
            // Un account tolto non ha più credenziale: «Non configurato».
            val accounts = ContiPrefs.list(context)
            val name = ownerName(provider, accounts)
            if (!store.hasCredential(provider)) {
                showMessage(context, views, id, side, name, RingTexts.NOT_CONFIGURED)
                manager.updateAppWidget(id, views)
                return
            }
            if (!store.isEnabled(accountBase(provider))) {
                showMessage(context, views, id, side, name, RingTexts.SERVICE_OFF)
                manager.updateAppWidget(id, views)
                return
            }
            // Revisione B3, punto 5: account tolto e riaggiunto con lo stesso numero (o rinominato): si sceglie di
            // nuovo (il tocco apre la scelta, con quell'account già selezionato) invece di mostrarne un altro in silenzio.
            if (ringAccountChanged(provider, RingConfig.accountName(context, id), accounts)) {
                showMessage(context, views, id, side, name, RingTexts.ACCOUNT_CHANGED)
                manager.updateAppWidget(id, views)
                return
            }

            val now = Instant.now()
            val service = ringService(provider, store.errors, name)
            val w = ringPick(provider, RingConfig.window(context, id), store.lastWindows, now)
            views.setTextViewText(R.id.ring_label, service)
            if (w == null) {
                views.setTextViewText(R.id.ring_window, "")
                views.setTextViewText(R.id.ring_sub, RingTexts.TAP_REFRESH)
                views.setImageViewBitmap(R.id.ring_image, ringBitmap(side, 0.0, "–"))
                views.setContentDescription(R.id.ring_image, "$service: nessun dato")
            } else {
                val pct = pctLabel(w.utilization)
                views.setTextViewText(R.id.ring_window, w.label)
                views.setTextViewText(R.id.ring_sub, ringSub(w, now))
                views.setImageViewBitmap(R.id.ring_image, ringBitmap(side, w.utilization, pct))
                views.setContentDescription(R.id.ring_image, "$service, ${w.label}: $pct")
            }
            views.setOnClickPendingIntent(R.id.ring_root, refreshIntent(context, id))
            manager.updateAppWidget(id, views)
        }

        /** Modalità «il più critico fra tutti i servizi» (mod. 63): il servizio mostrato cambia da solo. */
        private fun renderAny(context: Context, manager: AppWidgetManager, views: RemoteViews, id: Int, side: Int) {
            val store = Store(context)
            val now = Instant.now()
            // Senza servizi configurati e accesi non c'è niente da aggiornare: il tocco apre l'app, dove si accendono.
            // Rev. 6 A5: anche gli account in più, e ogni finestra conta per chi la possiede (windowOwner).
            val active = (SERVICES + Conti.servizi(context)).filter { store.isEnabled(it.id) && store.hasCredential(it.id) }
                .map { it.id }.toSet()
            if (active.isEmpty()) {
                showMessage(context, views, id, side, "Il più critico", RingTexts.NONE_ACTIVE)
                views.setTextViewText(R.id.ring_sub, "Tocca per aprire")
                views.setOnClickPendingIntent(R.id.ring_root, openAppIntent(context, id))
                manager.updateAppWidget(id, views)
                return
            }
            val w = ringPickAny(store.lastWindows.filter { windowOwner(it) in active }, now)
            // «⚠» come per il servizio singolo: l'ultimo controllo di chi possiede la finestra non è andato a buon fine.
            val title = if (w != null && errorMark(w, store.errors.keys).isNotEmpty()) "⚠ Il più critico" else "Il più critico"
            views.setTextViewText(R.id.ring_label, title)
            if (w == null) {
                views.setTextViewText(R.id.ring_window, "")
                views.setTextViewText(R.id.ring_sub, RingTexts.TAP_REFRESH)
                views.setImageViewBitmap(R.id.ring_image, ringBitmap(side, 0.0, "–"))
                views.setContentDescription(R.id.ring_image, "Il più critico: nessun dato")
            } else {
                val pct = pctLabel(w.utilization)
                val name = PROVIDER_NAMES[w.provider] ?: w.provider
                views.setTextViewText(R.id.ring_window, w.label)
                views.setTextViewText(R.id.ring_sub, ringSubAny(w, now))
                views.setImageViewBitmap(R.id.ring_image, ringBitmap(side, w.utilization, pct))
                views.setContentDescription(R.id.ring_image, "Il più critico: $name, ${w.label}: $pct")
            }
            views.setOnClickPendingIntent(R.id.ring_root, refreshIntent(context, id))
            manager.updateAppWidget(id, views)
        }

        /** Widget senza dati da mostrare (da configurare, servizio spento…): il tocco apre la configurazione. */
        private fun showMessage(context: Context, views: RemoteViews, id: Int, side: Int, title: String, message: String) {
            views.setTextViewText(R.id.ring_label, title)
            views.setTextViewText(R.id.ring_window, message)
            views.setTextViewText(R.id.ring_sub, RingTexts.TAP_CHOOSE)
            views.setImageViewBitmap(R.id.ring_image, ringBitmap(side, 0.0, "–"))
            views.setContentDescription(R.id.ring_image, "$title: $message")
            views.setOnClickPendingIntent(R.id.ring_root, configureIntent(context, id))
        }

        /**
         * Anello su Bitmap quadrata (lato ≤ 320 px per restare nel limite di memoria di RemoteViews),
         * con la % disegnata al centro: si ridimensiona con l'anello e non dipende dalla scala dei caratteri.
         */
        private fun ringBitmap(side: Int, util: Double, centerText: String): Bitmap {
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

            val text = Paint(Paint.ANTI_ALIAS_FLAG)
            text.color = 0xFFFFFFFF.toInt()
            text.typeface = Typeface.DEFAULT_BOLD
            text.textAlign = Paint.Align.CENTER
            text.textSize = side * 0.26f
            // Il testo deve stare nel foro dell'anello: se è troppo largo («100%», «120%») si rimpicciolisce.
            val maxWidth = (side - 2f * stroke) * 0.78f
            val width = text.measureText(centerText)
            if (width > maxWidth) text.textSize = text.textSize * maxWidth / width
            val y = side / 2f - (text.descent() + text.ascent()) / 2f
            canvas.drawText(centerText, side / 2f, y, text)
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

        private fun openAppIntent(context: Context, id: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .setData(Uri.parse("usageai://ring-open/$id"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return PendingIntent.getActivity(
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

    /** Servizio o account scelto («claude:@2»; [RING_ANY] = il più critico fra tutti), o null se non è ancora configurato. */
    fun provider(context: Context, id: Int): String? = prefs(context).getString("ring_${id}_provider", null)

    /** Chiave della finestra scelta; vuota = la più critica. */
    fun window(context: Context, id: Int): String = prefs(context).getString("ring_${id}_window", null) ?: ""

    /** Nome dell'account in più scelto («Lavoro»), o null per un servizio o per una configurazione di prima. */
    fun accountName(context: Context, id: Int): String? = prefs(context).getString("ring_${id}_account", null)

    fun save(context: Context, id: Int, provider: String, windowKey: String, accountName: String? = null) {
        val e = prefs(context).edit()
            .putString("ring_${id}_provider", provider)
            .putString("ring_${id}_window", windowKey)
        if (accountName != null) e.putString("ring_${id}_account", accountName) else e.remove("ring_${id}_account")
        e.commit()
    }

    fun remove(context: Context, id: Int) {
        prefs(context).edit()
            .remove("ring_${id}_provider")
            .remove("ring_${id}_window")
            .remove("ring_${id}_account")
            .apply()
    }

    private fun saved(context: Context): List<RingSaved> = ringSavedFromPrefs(prefs(context).all)

    /** «Rinomina» di un account in più: i 2×2 legati a lui prendono il nome nuovo (niente «Account cambiato»). */
    fun renameAccount(context: Context, accountId: String, oldName: String, newName: String) {
        val ids = ringWidgetsToRename(saved(context), accountId, oldName)
        if (ids.isEmpty()) return
        val e = prefs(context).edit()
        for (id in ids) e.putString("ring_${id}_account", newName)
        e.commit()
    }

    /** «Togli» di un account in più: i 2×2 legati a lui tornano a chiedere la scelta. */
    fun forgetAccount(context: Context, accountId: String) {
        for (id in ringWidgetsOfAccount(saved(context), accountId)) remove(context, id)
    }
}
