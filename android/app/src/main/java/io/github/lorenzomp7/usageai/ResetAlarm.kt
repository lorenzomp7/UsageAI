package io.github.lorenzomp7.usageai

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.Instant

/**
 * Allarme di sistema all'ora del prossimo reset (mod. 57): fa partire un controllo un minuto dopo il reset,
 * così l'avviso «di nuovo disponibile» (mod. 4) arriva entro pochi minuti invece che fino a 15 minuti dopo.
 * Senza permesso usa setAndAllowWhileIdle (qualche minuto di ritardo); all'ora esatta solo se l'utente
 * concede «Sveglie e promemoria» (SCHEDULE_EXACT_ALARM).
 */
object ResetAlarm {
    private const val REQUEST_CODE = 57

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

    /** Programma (o cancella) l'allarme secondo le impostazioni e le ultime finestre lette. */
    fun update(context: Context, now: Instant = Instant.now()) {
        val am = alarmManager(context) ?: return
        val store = Store(context)
        val pi = pendingIntent(context)
        val on = store.settings.resetEnabled && store.notificationsEnabled && store.backgroundEnabled
        val at: Instant? = if (on) nextResetAlarmAt(store.lastWindows, now) else null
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
}

/** All'allarme: un controllo subito. Se il reset c'è stato, evaluate manda l'avviso (mod. 4). */
class ResetAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        UsageWorker.runNow(context)
    }
}
