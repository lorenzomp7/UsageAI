package io.github.lorenzomp7.usageai

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import java.time.Instant

/**
 * Allarme di sistema all'ora del prossimo reset (mod. 57): fa partire un controllo un minuto dopo il reset,
 * così l'avviso «di nuovo disponibile» (mod. 4) arriva entro pochi minuti invece che fino a 15 minuti dopo.
 * Senza permesso usa setAndAllowWhileIdle (qualche minuto di ritardo); all'ora esatta solo se l'utente
 * concede «Sveglie e promemoria» (SCHEDULE_EXACT_ALARM).
 */
object ResetAlarm {
    private const val REQUEST_CODE = 57
    /** Nome diverso da quello di «Aggiorna ora»: KEEP non cancella un controllo già in corso. */
    private const val WORK_NAME = "usage_reset_alarm"
    /** Canale e notifica di primo piano propri (non in Notifier.kt): servono solo sotto Android 12. */
    private const val CH_CHECK = "reset_check"
    private const val FOREGROUND_ID = 5757

    private fun alarmManager(context: Context): AlarmManager? =
        context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    /** true se si possono programmare allarmi esatti (sempre sotto Android 12). */
    fun canExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = alarmManager(context) ?: return false
        return am.canScheduleExactAlarms()
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, ResetAlarmReceiver::class.java)
        return PendingIntent.getBroadcast(
            context, REQUEST_CODE, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /** Programma (o cancella) l'allarme secondo le impostazioni e le ultime finestre salvate. */
    fun update(context: Context, now: Instant = Instant.now()) {
        val am = alarmManager(context) ?: return
        val store = Store(context)
        val pi = pendingIntent(context)
        val on = shouldScheduleResetAlarm(store.settings, store.notificationsEnabled, store.backgroundEnabled)
        val at: Instant? = if (on) nextResetAlarmAt(store.lastWindows, now, store.state) else null
        if (at == null) {
            am.cancel(pi)
            return
        }
        val millis: Long = at.toEpochMilli()
        try {
            if (canExact(context)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
            }
        } catch (e: SecurityException) {
            // Permesso degli allarmi esatti revocato nel frattempo: ripiego senza permesso.
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
            } catch (e2: SecurityException) {
                // niente allarme: resta il controllo periodico ogni 15 minuti
            }
        }
    }

    /**
     * Controllo urgente all'allarme: lavoro «expedited», che parte anche col telefono in Doze
     * (se la quota è finita diventa un lavoro normale). È separato da «Aggiorna ora» e non lo sostituisce.
     */
    fun runCheck(context: Context) {
        val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val req = OneTimeWorkRequestBuilder<UsageWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(network)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, req)
    }

    /** Notifica di primo piano del controllo urgente (solo sotto Android 12 WorkManager la mostra). */
    fun foregroundInfo(context: Context): ForegroundInfo {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(CH_CHECK, "Controllo dopo il reset", NotificationManager.IMPORTANCE_MIN)
                .apply { description = "Compare per pochi secondi mentre l'app controlla i limiti all'ora del reset" }
        )
        val n: Notification = Notification.Builder(context, CH_CHECK)
            .setSmallIcon(R.drawable.ic_stat_usage)
            .setContentTitle("UsageAI")
            .setContentText("Controllo dei limiti dopo il reset…")
            .setOngoing(true)
            .build()
        return ForegroundInfo(FOREGROUND_ID, n)
    }
}

/** All'allarme: un controllo subito. Se il reset c'è stato, evaluate manda l'avviso (mod. 4). */
class ResetAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        ResetAlarm.runCheck(context)
    }
}

/** Dopo un riavvio o quando si concede il permesso degli allarmi esatti: riprogramma dall'ultimo stato salvato. */
class ResetAlarmRescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == ACTION_EXACT_ALARM_PERMISSION_CHANGED) {
            ResetAlarm.update(context)
        }
    }

    companion object {
        /** AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED (API 31), scritto per esteso. */
        private const val ACTION_EXACT_ALARM_PERMISSION_CHANGED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
    }
}
