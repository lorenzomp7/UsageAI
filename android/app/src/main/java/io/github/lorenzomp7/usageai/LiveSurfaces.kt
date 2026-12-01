package io.github.lorenzomp7.usageai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import java.time.Instant
import kotlin.math.roundToInt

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
    private const val CH_PINNED = "pinned"
    private const val PIN_ID = 3901          // 3901, 3902, 3903: un'icona per servizio fissato
    private const val ACTION_UPDATE = "io.github.lorenzomp7.usageai.UPDATE"

    /** Tasker e Automate: gli unici destinatari dei broadcast (espliciti, con setPackage). Un permesso dell'app non
     *  servirebbe: un'altra app non può dichiararlo, quindi un broadcast protetto non li raggiungerebbe. */
    val TASKER_PACKAGES = listOf("net.dinglisch.android.taskerm", "net.dinglisch.android.tasker", "com.llamalab.automate")

    /** Extra di Notification per chiedere la promozione (Live Update). Sull'API 36 non ha ancora un nome pubblico
     *  né Builder.setRequestPromotedOngoing (arrivano con la 36.1): è lo stesso valore che scrivono loro e
     *  NotificationCompat. */
    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

    /** Mod. 64: firma dell'ultima notifica fissa pubblicata (liveSignature e soglia), per non ripubblicarla uguale. */
    @Volatile
    private var lastLive: String? = null

    /** Ultima icona pubblicata per posizione (0..2), per non ripubblicarla uguale. Solo in memoria. */
    private val shownPins = HashMap<Int, PinShown>()

    /**
     * Dopo ogni controllo (UsageWorker) e dopo il salvataggio delle impostazioni (BarraStatoActivity e schermata
     * principale, per l'interruttore delle notifiche).
     */
    fun afterCheck(context: Context, windows: List<UsageWindow>, now: Instant) {
        // Un problema di una sola superficie non deve fermare il controllo né le altre superfici.
        runCatching { updateLive(context, windows, now) }.onFailure { logError(context, "notifica fissa", it) }
        runCatching { updatePins(context, windows, now) }.onFailure { logError(context, "icone nella barra di stato", it) }
        runCatching { sendTasker(context, windows, now) }.onFailure { logError(context, "Tasker e Automate", it) }
        runCatching { Scorciatoie.aggiorna(context, windows, now) }.onFailure { logError(context, "scorciatoie", it) }   // mod. 27
    }

    /** Una riga nel registro diagnostico (mod. 41): solo superficie e classe dell'errore, mai il messaggio. */
    private fun logError(context: Context, surface: String, e: Throwable) {
        runCatching { DiagLog.internal(context, surfaceErrorLine(Instant.now(), surface, e.javaClass.simpleName.ifEmpty { e.javaClass.name })) }
    }

    /** Toglie notifica fissa e icone (tutto spento). */
    fun clearAll(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.cancel(LIVE_ID)
        lastLive = null
        for (i in 0 until 3) cancelPin(nm, i)
    }

    private fun cancelPin(nm: NotificationManager, i: Int) {
        nm.cancel(PIN_ID + i)
        synchronized(shownPins) { shownPins.remove(i) }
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
            lastLive = null
            return
        }
        // Mod. 64: stessi titolo, testo, avanzamento e soglia, e notifica ancora visibile → niente da ripubblicare.
        val pct: Int = BarraPrefs.livePct(context)
        val signature = "${liveSignature(w, now)}\u0000$pct"
        val stillShown: Boolean = runCatching { nm.activeNotifications.any { it.id == LIVE_ID && it.tag == null } }
            .getOrDefault(false)
        if (signature == lastLive && stillShown) return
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
            // Android 16: barra di ProgressStyle a segmenti colorati (mod. 64: verde, arancione dalla soglia,
            // rosso da 90) e richiesta di promozione.
            b.setStyle(
                Notification.ProgressStyle()
                    .setProgressSegments(liveSegments(pct).map { Notification.ProgressStyle.Segment(it.first).setColor(it.second) })
                    .setProgress(p)
            )
            b.setShortCriticalText(pctLabel(w.utilization))
            b.addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
        } else {
            b.setProgress(100, p, false)
        }
        nm.notify(LIVE_ID, b.build())
        lastLive = signature
    }

    // ---------- mod. 39: percentuali nella barra di stato ----------

    private fun updatePins(context: Context, windows: List<UsageWindow>, now: Instant) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val picks: List<Pair<String, UsageWindow?>> =
            if (BarraPrefs.pinsOn(context) && canShow(context)) pinPicks(BarraPrefs.pins(context), windows, now) else emptyList()
        // Servizi tolti, o senza dati: la loro icona sparisce.
        for (i in 0 until 3) {
            if (picks.getOrNull(i)?.second == null) cancelPin(nm, i)
        }
        if (picks.none { it.second != null }) return
        // IMPORTANCE_LOW e non MIN: con MIN Android non mostra l'icona nella barra di stato.
        nm.createNotificationChannel(
            NotificationChannel(CH_PINNED, "Percentuali nella barra di stato", NotificationManager.IMPORTANCE_LOW)
                .apply {
                    description = "Una piccola icona con la % per ogni servizio fissato, aggiornata a ogni controllo"
                    setShowBadge(false)
                }
        )
        // Icone ancora visibili: una scorsa via o scaduta va ripubblicata anche se il contenuto è lo stesso.
        val active: Set<Int> = runCatching { nm.activeNotifications.filter { it.tag == null }.map { it.id }.toSet() }
            .getOrDefault(emptySet())
        for ((i, pick) in picks.withIndex()) {
            val w: UsageWindow = pick.second ?: continue
            val name: String = PROVIDER_NAMES[pick.first] ?: pick.first
            val number: String = pinText(w.utilization)
            val title = "$name ${pctLabel(w.utilization)}"
            val text = "${w.label} · ${compactReset(w.resetsAt, now)}"
            // Sparisce da sola al reset, o se nessun controllo la aggiorna entro due intervalli (dati vecchi).
            val timeout: Long = pinTimeoutMs(w, now)
            val shown = PinShown(pinKey(number, title, text), now.toEpochMilli() + timeout)
            val prev: PinShown? = synchronized(shownPins) { shownPins[i] }
            if (!pinNeedsRepost(prev, shown.key, shown.deadlineMs, (PIN_ID + i) in active)) continue
            val n = Notification.Builder(context, CH_PINNED)
                // Icona disegnata al volo con il numero (eccezione voluta all'icona di UsageAI).
                .setSmallIcon(Icon.createWithBitmap(pinBitmap(context, number)))
                .setContentTitle(title)
                .setContentText(text)
                .setTimeoutAfter(timeout)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                // Un gruppo per icona: così Android non le raggruppa da sé in un'unica voce.
                .setGroup("usageai.pin.$i")
                .setSortKey("pin$i")
                .setContentIntent(openApp(context, PIN_ID + i))
                .build()
            nm.notify(PIN_ID + i, n)
            synchronized(shownPins) { shownPins[i] = shown }
        }
    }

    /**
     * Icona della barra di stato: il numero in bianco grassetto su sfondo trasparente (Android la usa come
     * maschera), 24 dp di lato, con il testo ridotto finché ci sta.
     */
    private fun pinBitmap(context: Context, text: String): Bitmap {
        val size: Int = (24 * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(24)
        val bmp: Bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        var ts: Float = size * 0.95f
        paint.textSize = ts
        // Larghezza al massimo il lato; altezza delle cifre (ascent) al massimo il lato.
        while (ts > 6f && (paint.measureText(text) > size * 0.98f || -paint.ascent() * 0.75f > size * 0.9f)) {
            ts -= 0.5f
            paint.textSize = ts
        }
        val y: Float = size / 2f - (paint.descent() + paint.ascent()) / 2f
        Canvas(bmp).drawText(text, size / 2f, y, paint)
        return bmp
    }

    // ---------- mod. 28: Tasker e Automate ----------

    /**
     * Solo con l'interruttore acceso: per ogni finestra non informativa un broadcast UPDATE con gli extra di
     * taskerExtras (servizio, finestra, %, reset; nessuna credenziale), solo ai pacchetti di Tasker e Automate.
     * Poi chiede di rivalutare subito la condizione «oltre X%» (Locale API, REQUEST_QUERY).
     */
    private fun sendTasker(context: Context, windows: List<UsageWindow>, now: Instant) {
        if (!BarraPrefs.taskerOn(context)) return
        for (w in windows) {
            if (w.isInfo) continue
            val extras: List<Pair<String, String>> = taskerExtras(w, now)
            for (p in TASKER_PACKAGES) {
                val i = Intent(ACTION_UPDATE).setPackage(p)
                for ((k, v) in extras) i.putExtra(k, v)
                context.sendBroadcast(i)
            }
        }
        for (p in TASKER_PACKAGES) {
            context.sendBroadcast(
                Intent(LocaleApi.ACTION_REQUEST_QUERY).setPackage(p)
                    .putExtra(LocaleApi.EXTRA_ACTIVITY, TaskerConditionActivity::class.java.name)
            )
        }
    }
}
