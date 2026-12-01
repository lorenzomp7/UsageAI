package io.github.lorenzomp7.usageai

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import java.time.Instant

/**
 * Impostazioni degli avvisi in più (B2, quarta tornata), fuori da Store: stesso file di preferenze «usageai», chiavi
 * proprie. Qui non ci sono credenziali (quelle restano in Store, cifrate con il Keystore).
 */
object AvvisiPiuPrefs {
    private const val RESERVE = "reserve_pct"
    private const val RESERVE_NOTIFIED = "reserve_notified"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("usageai", Context.MODE_PRIVATE)

    private fun readSet(context: Context, key: String): Set<String> {
        val raw = prefs(context).getString(key, null) ?: return emptySet()
        val arr = runCatching { Json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return emptySet()
        return arr.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }.toSet()
    }

    private fun writeSet(context: Context, key: String, keys: Set<String>) {
        prefs(context).edit().putString(key, buildJsonArray { keys.sorted().forEach { add(JsonPrimitive(it)) } }.toString()).apply()
    }

    /** Mod. 43: riserva dei periodi lunghi (0, 10, 20 o 30%; 0 = nessuna, il default). */
    fun reserve(context: Context): Int = prefs(context).getInt(RESERVE, 0).takeIf { it in RESERVE_OPTIONS } ?: 0

    fun setReserve(context: Context, pct: Int) {
        prefs(context).edit().putInt(RESERVE, if (pct in RESERVE_OPTIONS) pct else 0).apply()
    }

    fun reserveNotified(context: Context): Set<String> = readSet(context, RESERVE_NOTIFIED)

    fun setReserveNotified(context: Context, keys: Set<String>) = writeSet(context, RESERVE_NOTIFIED, keys)
}

/** Avvisi in più, aggiunti a quelli del controllo in UsageWorker. Un errore qui non ferma mai il controllo. */
object AvvisiPiu {
    @Synchronized
    fun check(context: Context, windows: List<UsageWindow>, state: Map<String, WindowState>, now: Instant): List<Alert> {
        val out = mutableListOf<Alert>()
        runCatching {   // mod. 43: riserva settimanale
            val notified: Set<String> = AvvisiPiuPrefs.reserveNotified(context)
            val (alerts, next) = reserveAlerts(windows, AvvisiPiuPrefs.reserve(context), notified, now)
            if (next != notified) AvvisiPiuPrefs.setReserveNotified(context, next)
            out += alerts
        }.onFailure { DiagLog.internal(context, "Avvisi della riserva: ${it.javaClass.simpleName}") }
        return out
    }
}
