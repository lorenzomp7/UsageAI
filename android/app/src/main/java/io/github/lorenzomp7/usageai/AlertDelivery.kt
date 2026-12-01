package io.github.lorenzomp7.usageai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import java.time.Instant

/**
 * Consegna degli avvisi (mod. 5, 26, 38): ore di silenzio con riassunto alla fine, «Silenzia fino al reset»
 * per finestra, pulsanti «Aggiorna» e «Silenzia fino al reset», un gruppo di notifiche per servizio e un canale
 * senza suono per la quota non usata. Notifier.kt resta com'è: l'accesso scaduto passa ancora da lì, subito.
 */
object AlertDelivery {
    const val ACTION_REFRESH = "io.github.lorenzomp7.usageai.NOTIF_REFRESH"
    const val ACTION_MUTE = "io.github.lorenzomp7.usageai.NOTIF_MUTE"
    const val EXTRA_WINDOW = "window_key"
    const val EXTRA_RESETS_AT = "resets_at"
    const val EXTRA_NOTIF_ID = "notif_id"
    /** Stesso id del canale di Notifier: lo crea Notifier.createChannels. */
    private const val CH_ALERTS = "alerts"
    private const val CH_UNUSED = "unused"
    private const val CH_INFO = "info"   // mod. 58 e 44 (D10)
    const val QUIET_SUMMARY_ID = 3838

    /** Lettura e scrittura dei silenzi per finestra, fra il controllo e il pulsante «Silenzia». */
    private val mutedLock = Any()

    private fun createChannels(context: Context) {
        Notifier.createChannels(context)
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CH_UNUSED, "Quota non usata", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Avvisi di quota non usata prima del reset, senza suono" }
        )
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CH_INFO, "Riepiloghi e suggerimenti", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Riepilogo del lunedì e «molto spazio nella sessione», senza suono" }
        )
    }

    /** Pubblica gli avvisi di un controllo, oppure li tiene da parte nelle ore di silenzio. */
    fun deliver(context: Context, alerts: List<Alert>, windows: List<UsageWindow>, now: Instant) {
        if (!Notifier.canNotify(context)) return
        val store = Store(context)
        if (!store.notificationsEnabled) return
        createChannels(context)

        val muted: Map<String, String> = synchronized(mutedLock) {
            val saved = store.mutedWindows
            val cleaned = cleanMuted(saved, windows, now)
            if (cleaned != saved) store.mutedWindows = cleaned
            cleaned
        }
        val visible: List<Alert> = filterMuted(alerts, muted, windows)

        val queue: List<QueuedAlert> = store.quietQueue
        val routed: Routed = routeAlerts(visible, queue, now, store.quietHours, windows = windows)
        if (routed.queue != queue) store.quietQueue = routed.queue
        // Alla fine del silenzio: niente avvisi di finestre già azzerate o silenziate nel frattempo.
        val flushed: List<QueuedAlert> = freshQueued(routed.flushed, muted, now)

        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val keys: List<String> = windows.map { it.key }
        val posted = mutableMapOf<String, MutableMap<Int, Child>>()   // servizio -> id -> figlio
        for (a in routed.post) {
            val id: Int = a.key.hashCode()
            val wk: String? = windowKeyOf(a.key, keys)
            val w: UsageWindow? = if (wk == null) null else windows.firstOrNull { it.key == wk }
            val channel: String = alertChannelOf(a.key)
            val b = Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_stat_usage)
                .setContentTitle(a.title)
                .setContentText(a.text)
                .setStyle(Notification.BigTextStyle().bigText(a.text))
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .setGroup(groupKeyOf(a.key))
                .addAction(action(context, "Aggiorna", refreshIntent(context, id)))
            // La finestra negli extra: «Silenzia» toglie tutte le notifiche di quella finestra.
            if (wk != null) b.addExtras(Bundle().apply { putString(EXTRA_WINDOW, wk) })
            b.addExtras(Bundle().apply { putString(EXTRA_ALERT, a.key) })   // per «Togli» un account (cancelAccount)
            val resetsAt: Instant? = w?.resetsAt
            if (wk != null && resetsAt != null && canMute(a.key, w)) {
                b.addAction(action(context, "Silenzia fino al reset", muteIntent(context, id, wk, resetsAt.toString())))
            }
            nm.notify(id, b.build())
            posted.getOrPut(providerOf(a.key)) { mutableMapOf() }[id] = Child(a.title, channel)
        }
        for ((provider, mine) in posted) updateGroupSummary(context, nm, provider, added = mine)

        quietSummary(flushed)?.let { (title, text) ->
            // Senza suono se sono tutti avvisi di quota non usata.
            val n = Notification.Builder(context, groupChannelOf(flushed.map { alertChannelOf(it.key) }))
                .setSmallIcon(R.drawable.ic_stat_usage)
                .setContentTitle(title)
                .setContentText(text.substringBefore('\n'))
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .build()
            nm.notify(QUIET_SUMMARY_ID, n)
        }
    }

    /** Una notifica figlia di un gruppo: titolo e canale. */
    private data class Child(val title: String, val channel: String)

    /**
     * Notifica riassuntiva del gruppo di un servizio: i titoli dei figli ancora visibili, più quelli appena
     * pubblicati ([added]) e meno quelli appena cancellati ([removed]), che potrebbero non essere ancora
     * nell'elenco delle notifiche attive. Senza figli il riassunto si cancella. Il canale è «Quota non usata»
     * se lo sono tutti i figli.
     */
    private fun updateGroupSummary(
        context: Context,
        nm: NotificationManager,
        provider: String,
        added: Map<Int, Child> = emptyMap(),
        removed: Set<Int> = emptySet(),
    ) {
        val group: String = groupKeyOf(provider)
        val summaryId: Int = ("group:$provider").hashCode()
        val children = linkedMapOf<Int, Child>()
        runCatching {
            for (sbn in nm.activeNotifications) {
                val n = sbn.notification
                if (n.group != group || (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
                val title: String = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: continue
                children[sbn.id] = Child(title, n.channelId ?: CH_ALERTS)
            }
        }
        children.putAll(added)
        removed.forEach { children.remove(it) }
        if (children.isEmpty()) {
            nm.cancel(summaryId)
            return
        }
        val name: String = PROVIDER_NAMES[provider] ?: if (provider == "riepilogo") "UsageAI" else provider   // mod. 44
        val inbox = Notification.InboxStyle()
        children.values.forEach { inbox.addLine(it.title) }
        val n = Notification.Builder(context, groupChannelOf(children.values.map { it.channel }))
            .setSmallIcon(R.drawable.ic_stat_usage)
            .setContentTitle(name)
            .setContentText("Avvisi di $name")
            .setStyle(inbox)
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .setGroup(group)
            .setGroupSummary(true)
            .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
            .build()
        nm.notify(summaryId, n)
    }

    /**
     * Dopo «Silenzia»: toglie tutte le notifiche di quella finestra (la toccata e le altre con la stessa finestra
     * negli extra), poi aggiorna il riassunto del gruppo o lo cancella se è rimasto senza figli.
     */
    internal fun cancelWindow(context: Context, windowKey: String, tappedId: Int) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val ids = mutableSetOf<Int>()
        if (tappedId != 0) ids += tappedId
        runCatching {
            for (sbn in nm.activeNotifications) {
                if (sbn.notification.extras?.getString(EXTRA_WINDOW) == windowKey) ids += sbn.id
            }
        }
        ids.forEach { nm.cancel(it) }
        createChannels(context)
        updateGroupSummary(context, nm, providerOf(windowKey), removed = ids)
    }

    /** Chiave dell'avviso negli extra della notifica: «Togli» un account cancella le sue (mod. 20 e 60). */
    private const val EXTRA_ALERT = "alert_key"

    /**
     * Account in più tolto: cancella le sue notifiche (avviso o finestra dell'account negli extra), aggiorna il
     * riassunto del gruppo del servizio e dimentica i suoi silenzi «fino al reset».
     */
    internal fun cancelAccount(context: Context, id: String) {
        if (!isAccountId(id)) return
        synchronized(mutedLock) {
            val store = Store(context)
            val muted = store.mutedWindows
            val cleaned = withoutAccount(muted, id)
            if (cleaned != muted) store.mutedWindows = cleaned
        }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val ids = mutableSetOf<Int>()
        runCatching {
            for (sbn in nm.activeNotifications) {
                val extras = sbn.notification.extras ?: continue
                val keys = listOfNotNull(extras.getString(EXTRA_ALERT), extras.getString(EXTRA_WINDOW))
                if (keys.any { isAccountKey(it, id) }) ids += sbn.id
            }
        }
        if (ids.isEmpty()) return
        ids.forEach { nm.cancel(it) }
        createChannels(context)
        updateGroupSummary(context, nm, accountBase(id), removed = ids)
    }

    internal fun mute(context: Context, windowKey: String, resetsAtIso: String) {
        synchronized(mutedLock) {
            val store = Store(context)
            store.mutedWindows = muteWindow(store.mutedWindows, windowKey, resetsAtIso)
        }
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun action(context: Context, label: String, pi: PendingIntent): Notification.Action =
        Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_stat_usage), label, pi).build()

    /** Broadcast esplicito e immutabile; requestCode = id della notifica, data diversa per azione. */
    private fun refreshIntent(context: Context, notifId: Int): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java)
            .setAction(ACTION_REFRESH)
            .setData(Uri.parse("usageai://refresh"))
            .putExtra(EXTRA_NOTIF_ID, notifId)
        return PendingIntent.getBroadcast(
            context, notifId, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /**
     * Come refreshIntent, con la finestra nella data: gli extra da soli non distinguono i PendingIntent.
     * requestCode = id + 1, diverso da quello di «Aggiorna» della stessa notifica.
     */
    private fun muteIntent(context: Context, notifId: Int, windowKey: String, resetsAtIso: String): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java)
            .setAction(ACTION_MUTE)
            .setData(Uri.parse("usageai://mute/${Uri.encode(windowKey)}"))
            .putExtra(EXTRA_WINDOW, windowKey)
            .putExtra(EXTRA_RESETS_AT, resetsAtIso)
            .putExtra(EXTRA_NOTIF_ID, notifId)
        return PendingIntent.getBroadcast(
            context, notifId + 1, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/** Pulsanti delle notifiche: «Aggiorna» fa partire un controllo, «Silenzia fino al reset» zittisce la finestra. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val i: Intent = intent ?: return
        when (i.action) {
            AlertDelivery.ACTION_REFRESH -> {
                UsageWorker.runNow(context)
                Toast.makeText(context, "Aggiornamento in corso", Toast.LENGTH_SHORT).show()
            }
            AlertDelivery.ACTION_MUTE -> {
                val windowKey: String = i.getStringExtra(AlertDelivery.EXTRA_WINDOW) ?: return
                val resetsAt: String = i.getStringExtra(AlertDelivery.EXTRA_RESETS_AT) ?: return
                AlertDelivery.mute(context, windowKey, resetsAt)
                val id: Int = i.getIntExtra(AlertDelivery.EXTRA_NOTIF_ID, 0)
                AlertDelivery.cancelWindow(context, windowKey, id)
            }
        }
    }
}
