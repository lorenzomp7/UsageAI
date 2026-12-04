package io.github.lorenzomp7.usageai

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/*
 * Mod. 8: stato dei servizi (pallino giallo o rosso e notifica facoltativa dei disservizi gravi).
 * La logica pura sta in StatusLogic.kt; qui le impostazioni, la lettura e l'interfaccia.
 */

/** Impostazioni della mod. 8: stesso file di preferenze di Store, chiavi proprie. */
object StatusPrefs {
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("usageai", Context.MODE_PRIVATE)

    /** Pallini di stato (acceso di default). */
    fun enabled(context: Context): Boolean = prefs(context).getBoolean("status_on", true)
    fun setEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean("status_on", on).apply()

    /** Notifica quando inizia un disservizio grave (spenta di default). */
    fun alertEnabled(context: Context): Boolean = prefs(context).getBoolean("status_alert_on", false)
    fun setAlertEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean("status_alert_on", on).apply()

    fun statuses(context: Context): Map<String, ServiceStatus> =
        statusesFromJson(prefs(context).getString("service_status", null))
    fun setStatuses(context: Context, m: Map<String, ServiceStatus>) =
        prefs(context).edit().putString("service_status", statusesToJson(m)).apply()

    /** Ultima lettura del feed di Google (ms). */
    fun googleAt(context: Context): Long = prefs(context).getLong("status_google_at", 0L)
    fun setGoogleAt(context: Context, ms: Long) = prefs(context).edit().putLong("status_google_at", ms).apply()

    /** Rev. 6: disservizi gravi iniziati nelle ore di silenzio, in attesa della fine (statusAlertAfterQuiet). */
    fun pending(context: Context): Set<String> = prefs(context).getStringSet("status_pending", emptySet())?.toSet() ?: emptySet()
    fun setPending(context: Context, set: Set<String>) = prefs(context).edit().putStringSet("status_pending", set).apply()
}

/**
 * Lettura delle pagine di stato pubbliche, senza credenziali né cookie. Gira dopo il controllo dei consumi e
 * fuori dal suo Mutex (UsageChecker.check): lenta o annullata non ferma mai gli avvisi di consumo.
 */
object ServiceStatusCheck {
    private const val CHANNEL = "status"
    /** Per ogni pagina: 8 s per collegarsi e 8 s per ogni lettura, così l'I/O bloccante resta entro il limite totale. */
    private const val READ_TIMEOUT_MS = 8_000
    private const val TOTAL_TIMEOUT_MS = 20_000L
    /** Una lettura alla volta: se ne è già in corso una, questa si salta (niente notifiche doppie). */
    private val running = Mutex()

    /** Servizi accesi con una credenziale, propria o di un account in più (rev. 6: senza decifrare niente). */
    fun activeIds(context: Context): Set<String> {
        val store = Store(context)
        return statusActiveIds(SERVICES.map { it.id }, ContiPrefs.list(context).map { accountId(it.service, it.n) },
            store::isEnabled, store::hasCredential)
    }

    /** true se gli stati salvati sono cambiati (allora va ridisegnato il widget). */
    suspend fun run(context: Context, now: Instant = Instant.now()): Boolean {
        if (!running.tryLock()) return false
        return try {
            check(context, Http(context), activeIds(context), now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false   // lo stato dei servizi non deve mai fermare il controllo dei consumi
        } finally {
            running.unlock()
        }
    }

    private suspend fun check(context: Context, http: Http, activeIds: Set<String>, now: Instant): Boolean {
        if (!StatusPrefs.enabled(context)) return false
        val old = StatusPrefs.statuses(context)
        val googleNow = googleDue(StatusPrefs.googleAt(context), now)
        val sources = STATUS_SOURCES.filter { it.provider in activeIds && (!it.google || googleNow) }
        if (sources.any { it.google }) StatusPrefs.setGoogleAt(context, now.toEpochMilli())
        // Risultati raccolti man mano: con il tempo scaduto restano quelli già arrivati.
        val read = ConcurrentHashMap<String, Pair<StatusLevel, String>>()
        withTimeoutOrNull(TOTAL_TIMEOUT_MS) {
            coroutineScope {
                sources.map { src ->
                    async {
                        runCatching {
                            // Fuori dal registro diagnostico (mod. 41): le letture di stato lo riempirebbero.
                            val body = Http.require(http.get(src.apiUrl, mapOf("Accept" to "application/json"),
                                timeoutMs = READ_TIMEOUT_MS, diag = false))
                            read[src.provider] = if (src.google) parseGoogleIncidents(body, now) else parseStatuspage(body)
                        }
                    }
                }.awaitAll()
            }
        }
        val updated = old.filterKeys { it in activeIds }.toMutableMap()
        // rev. 6 (A6): nelle ore di silenzio il disservizio aspetta la fine, e arriva solo se è ancora grave
        val quiet = isQuiet(now, Store(context).quietHours)
        var pending = StatusPrefs.pending(context)
        for (src in sources) {
            val (level, text) = read[src.provider] ?: continue   // errore: resta lo stato di prima (vecchio dopo 60 min)
            // Confronto con il livello salvato senza scadenza: dopo Doze lo stesso disservizio non si ripete.
            val (next, notify) = applyStatusRead(old[src.provider], level, text, src.pageUrl, now)
            updated[src.provider] = next
            val r = statusAlertAfterQuiet(src.provider, notify, next.level, quiet, pending)
            pending = r.pending
            if (r.post) alert(context, src.provider, next, now)
        }
        StatusPrefs.setPending(context, pending.filter { it in activeIds }.toSet())
        StatusPrefs.setStatuses(context, updated)
        return statusesVisiblyChanged(old, updated, now)
    }

    /** Disservizio grave appena iniziato o ancora in corso alla fine delle ore di silenzio (statusAlertAfterQuiet). */
    private fun alert(context: Context, provider: String, s: ServiceStatus, now: Instant) {
        if (!StatusPrefs.alertEnabled(context)) return
        val store = Store(context)
        if (!Notifier.canNotify(context) || !store.notificationsEnabled) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Stato dei servizi", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Quando un servizio AI ha un disservizio grave" }
        )
        val name = PROVIDER_NAMES[provider] ?: provider
        val text = (s.text.ifBlank { "Disservizio in corso" }).trimEnd('.') + ". Tocca per la pagina di stato."
        val id = ("status:$provider").hashCode()
        val open = PendingIntent.getActivity(
            context, id, Intent(Intent.ACTION_VIEW, Uri.parse(s.page)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_usage)
            .setContentTitle("$name: disservizio in corso")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(id, n)
    }
}

/** Pallino e riga dello stato nell'app e nel widget. */
object ServiceStatusUi {
    /** Stato da mostrare: null con i pallini spenti, se va tutto bene o se la lettura è vecchia. */
    private fun shown(context: Context, provider: String): ServiceStatus? {
        if (!StatusPrefs.enabled(context)) return null
        val s = StatusPrefs.statuses(context)[provider]?.let { staleStatus(it, Instant.now()) } ?: return null
        return s.takeIf { statusLine(it) != null && statusColor(it.level) != null }
    }

    private fun openPage(activity: Activity, page: String) {
        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) }
    }

    /** Aggiunge « ●» colorato al titolo del servizio; il tocco apre la pagina di stato. */
    fun decorate(activity: Activity, title: TextView, provider: String) {
        val s = shown(activity, provider) ?: return
        val color = statusColor(s.level) ?: return
        val label = title.text.toString()
        title.text = SpannableStringBuilder(label).append(" ●", ForegroundColorSpan(color), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        title.contentDescription = "$label. ${statusLine(s)?.removePrefix("● ")}"
        title.setOnClickListener { openPage(activity, s.page) }
    }

    /** Riga colorata sotto il titolo, oppure null. */
    fun row(activity: Activity, provider: String): TextView? {
        val s = shown(activity, provider) ?: return null
        val color = statusColor(s.level) ?: return null
        return TextView(activity).apply {
            text = statusLine(s) + " · tocca per la pagina di stato"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(color)
            setOnClickListener { openPage(activity, s.page) }
        }
    }

    /** «● » colorato davanti all'etichetta del widget. */
    fun widgetLabel(context: Context, label: String, provider: String): CharSequence {
        val s = shown(context, provider) ?: return label
        val color = statusColor(s.level) ?: return label
        return SpannableStringBuilder().append("● ", ForegroundColorSpan(color), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE).append(label)
    }
}
