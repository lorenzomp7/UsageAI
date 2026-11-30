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
    const val QUIET_SUMMARY_ID = 3838

    /** Lettura e scrittura dei silenzi per finestra, fra il controllo e il pulsante «Silenzia». */
    private val mutedLock = Any()

    private fun createChannels(context: Context) {
        Notifier.createChannels(context)
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CH_UNUSED, "Quota non usata", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Avvisi di quota non usata prima del reset, senza suono" }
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
        val routed: Routed = routeAlerts(visible, queue, now, store.quietHours)
        if (routed.queue != queue) store.quietQueue = routed.queue

        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val keys: List<String> = windows.map { it.key }
        val posted = mutableMapOf<String, MutableMap<Int, String>>()   // servizio -> id -> titolo
        for (a in routed.post) {
            val id: Int = a.key.hashCode()
            val wk: String? = windowKeyOf(a.key, keys)
            val w: UsageWindow? = if (wk == null) null else windows.firstOrNull { it.key == wk }
            val channel: String = if (a.key.endsWith(":unused")) CH_UNUSED else CH_ALERTS
            val b = Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_stat_usage)
                .setContentTitle(a.title)
                .setContentText(a.text)
                .setStyle(Notification.BigTextStyle().bigText(a.text))
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .setGroup(groupKeyOf(a.key))
                .addAction(action(context, "Aggiorna", refreshIntent(context, id)))
            val resetsAt: Instant? = w?.resetsAt
            if (wk != null && resetsAt != null && canMute(a.key, w)) {
                b.addAction(action(context, "Silenzia fino al reset", muteIntent(context, id, wk, resetsAt.toString())))
            }
            nm.notify(id, b.build())
            posted.getOrPut(providerOf(a.key)) { mutableMapOf() }[id] = a.title
        }
        for ((provider, mine) in posted) postGroupSummary(context, nm, provider, mine)

        quietSummary(routed.flushed)?.let { (title, text) ->
            val n = Notification.Builder(context, CH_ALERTS)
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

    /** Notifica riassuntiva del gruppo di un servizio: i titoli delle sue notifiche ancora visibili. */
    private fun postGroupSummary(context: Context, nm: NotificationManager, provider: String, justPosted: Map<Int, String>) {
        val group: String = groupKeyOf(provider)
        val titles = linkedMapOf<Int, String>()
        runCatching {
            for (sbn in nm.activeNotifications) {
                val n = sbn.notification
                if (n.group != group || (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
                n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.let { titles[sbn.id] = it.toString() }
            }
        }
        titles.putAll(justPosted)   // quelle appena pubblicate potrebbero non essere ancora nell'elenco
        val name: String = PROVIDER_NAMES[provider] ?: provider
        val inbox = Notification.InboxStyle()
        titles.values.forEach { inbox.addLine(it) }
        val n = Notification.Builder(context, CH_ALERTS)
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
        nm.notify(("group:$provider").hashCode(), n)
    }

    /**
     * Dopo «Silenzia»: toglie la notifica [cancelledId] e, se nel gruppo resta solo la riassuntiva, anche quella.
     * [cancelledId] non si conta: la cancellazione potrebbe non essere ancora nell'elenco delle notifiche attive.
     */
    internal fun cancelAndTidyGroup(context: Context, provider: String, cancelledId: Int) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (cancelledId != 0) nm.cancel(cancelledId)
        val group: String = groupKeyOf(provider)
        val children: Int = runCatching {
            nm.activeNotifications.count { sbn ->
                sbn.id != cancelledId && sbn.notification.group == group &&
                    (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
            }
        }.getOrDefault(1)
        if (children == 0) nm.cancel(("group:$provider").hashCode())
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
            AlertDelivery.ACTION_REFRESH -> UsageWorker.runNow(context)
            AlertDelivery.ACTION_MUTE -> {
                val windowKey: String = i.getStringExtra(AlertDelivery.EXTRA_WINDOW) ?: return
                val resetsAt: String = i.getStringExtra(AlertDelivery.EXTRA_RESETS_AT) ?: return
                AlertDelivery.mute(context, windowKey, resetsAt)
                val id: Int = i.getIntExtra(AlertDelivery.EXTRA_NOTIF_ID, 0)
                AlertDelivery.cancelAndTidyGroup(context, providerOf(windowKey), id)
            }
        }
    }
}
