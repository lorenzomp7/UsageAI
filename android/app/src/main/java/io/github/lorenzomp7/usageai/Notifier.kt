package io.github.lorenzomp7.usageai

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

object Notifier {
    private const val CH_ALERTS = "alerts"
    private const val CH_ACCOUNT = "account"
    private const val CH_UPDATE = "update"          // mod. 35
    private const val UPDATE_NOTIFICATION_ID = 35
    private const val CONFIRM_NOTIFICATION_ID = 36

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, "Soglie di consumo", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Avvisi quando superi le soglie o vai troppo veloce" }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ACCOUNT, "Accesso", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Accesso a un servizio scaduto" }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_UPDATE, "Aggiornamenti", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Nuova versione di UsageAI disponibile" }
        )
    }

    fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun alert(context: Context, alert: Alert) =
        post(context, CH_ALERTS, alert.key.hashCode(), alert.title, alert.text)

    fun authExpired(context: Context, serviceName: String, detail: String) =
        post(context, CH_ACCOUNT, ("auth:$serviceName").hashCode(), "UsageAI: accesso a $serviceName scaduto",
            detail.ifBlank { "Apri l'app e rifai l'accesso per continuare a ricevere gli avvisi." })

    /** Mod. 35: nuova versione. Il tocco apre l'app, che chiede conferma prima di scaricare e installare. */
    fun update(context: Context, info: UpdateInfo) {
        if (!canNotify(context)) return
        if (!Store(context).notificationsEnabled) return
        createChannels(context)
        val open = PendingIntent.getActivity(
            context, 35,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(Updater.EXTRA_UPDATE, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = if (Updater.installedNeedsReinstall(context)) {
            "Per passare alla nuova firma serve una reinstallazione, una volta sola: tocca per i dettagli."
        } else {
            "Tocca per scaricarla e installarla. Dati e credenziali restano."
        }
        val n = Notification.Builder(context, CH_UPDATE)
            .setSmallIcon(R.drawable.ic_stat_usage)
            .setContentTitle("UsageAI: nuova versione ${info.versionName} (build ${info.versionCode})")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(UPDATE_NOTIFICATION_ID, n)
    }

    /**
     * Mod. 35: la conferma di installazione non si è potuta aprire (app non in primo piano).
     * Chiesta dall'utente con «Installa», quindi esce anche con le notifiche di UsageAI spente.
     */
    fun installConfirm(context: Context, confirm: Intent) {
        if (!canNotify(context)) return
        createChannels(context)
        val open = PendingIntent.getActivity(
            context, CONFIRM_NOTIFICATION_ID, confirm,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = "Tocca per confermare l'installazione della nuova versione."
        val n = Notification.Builder(context, CH_UPDATE)
            .setSmallIcon(R.drawable.ic_stat_usage)
            .setContentTitle("UsageAI: aggiornamento pronto")
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(CONFIRM_NOTIFICATION_ID, n)
    }

    private fun post(context: Context, channel: String, id: Int, title: String, text: String) {
        if (!canNotify(context)) return
        if (!Store(context).notificationsEnabled) return
        createChannels(context)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_usage)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(id, n)
    }
}
