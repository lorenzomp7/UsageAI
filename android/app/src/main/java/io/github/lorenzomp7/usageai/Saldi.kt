package io.github.lorenzomp7.usageai

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import java.time.Instant

/**
 * Impostazioni dei saldi (mod. 14 e 52), fuori da Store: stesso file di preferenze «usageai», chiavi proprie.
 * Qui non ci sono credenziali (quelle restano in Store, cifrate con il Keystore).
 */
object SaldiPrefs {
    private const val LOW = "balance_low"
    private const val DEFAULT_LOW = 5.0
    private const val EXPIRY_ON = "expiry_alert_on"
    private const val EXPIRY_NOTIFIED = "expiry_notified"
    private const val COPILOT_NOTIFIED = "copilot_overage_notified"   // mod. 50

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("usageai", Context.MODE_PRIVATE)

    /** Soglia del saldo basso (nella valuta del saldo): un numero finito da 0 a 10000, altrimenti 5. */
    fun lowThreshold(context: Context): Double =
        prefs(context).getString(LOW, null)?.trim()?.replace(',', '.')?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it in 0.0..10000.0 } ?: DEFAULT_LOW

    fun setLowThreshold(context: Context, value: Double) {
        prefs(context).edit().putString(LOW, value.toString()).apply()
    }

    /** La soglia come si scrive nel campo: «5», «2,5». */
    fun lowThresholdText(context: Context): String {
        val v = lowThreshold(context)
        return if (v == Math.floor(v)) v.toLong().toString() else v.toString().replace('.', ',')
    }

    /** Mod. 52: avviso dei crediti in scadenza (spento di default). */
    fun expiryAlertOn(context: Context): Boolean = prefs(context).getBoolean(EXPIRY_ON, false)

    fun setExpiryAlertOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(EXPIRY_ON, on).apply()
    }

    /** Chiavi dei crediti in scadenza già avvisati («perplexity:expiring:<secondi>»), salvate come array JSON. */
    fun expiryNotified(context: Context): Set<String> {
        val raw = prefs(context).getString(EXPIRY_NOTIFIED, null) ?: return emptySet()
        val arr = runCatching { Json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return emptySet()
        return arr.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }.toSet()
    }

    fun setExpiryNotified(context: Context, keys: Set<String>) {
        prefs(context).edit().putString(EXPIRY_NOTIFIED, buildJsonArray { keys.sorted().forEach { add(JsonPrimitive(it)) } }.toString()).apply()
    }

    /** Mod. 50: proprietari («copilot», «copilot:@2») già avvisati di Copilot oltre i compresi, come array JSON. */
    fun copilotNotified(context: Context): Set<String> {
        val raw = prefs(context).getString(COPILOT_NOTIFIED, null) ?: return emptySet()
        val arr = runCatching { Json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return emptySet()
        return arr.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }.toSet()
    }

    fun setCopilotNotified(context: Context, owners: Set<String>) {
        prefs(context).edit().putString(COPILOT_NOTIFIED, buildJsonArray { owners.sorted().forEach { add(JsonPrimitive(it)) } }.toString()).apply()
    }
}

/** Mod. 52 e 50: avvisi dei crediti in scadenza e di Copilot oltre i compresi, aggiunti a quelli del controllo in UsageWorker. */
object SaldiAvvisi {
    @Synchronized
    fun check(context: Context, windows: List<UsageWindow>, now: Instant): List<Alert> {
        val notified: Set<String> = SaldiPrefs.expiryNotified(context)
        val (alerts, next) = expiryAlerts(windows, now, SaldiPrefs.expiryAlertOn(context), notified)
        if (next != notified) SaldiPrefs.setExpiryNotified(context, next)
        // Mod. 50: sempre acceso (basta «Notifiche attive»), un avviso per proprietario finché la riga resta
        val copilotNotified: Set<String> = SaldiPrefs.copilotNotified(context)
        // proprietari Copilot configurati e accesi: un account tolto o Copilot spento escono dai già avvisati
        val store = Store(context)
        val attivi: Set<String> = if (!store.isEnabled("copilot")) emptySet() else
            (listOf("copilot").filter { store.hasCredential(it) } + ContiPrefs.list(context)
                .filter { it.service == "copilot" && store.hasCredential(accountId(it.service, it.n)) }
                .map { accountId(it.service, it.n) }).toSet()
        val (copilot, copilotNext) = copilotOverageAlerts(windows, copilotNotified, attivi)
        if (copilotNext != copilotNotified) SaldiPrefs.setCopilotNotified(context, copilotNext)
        return alerts + copilot
    }
}
