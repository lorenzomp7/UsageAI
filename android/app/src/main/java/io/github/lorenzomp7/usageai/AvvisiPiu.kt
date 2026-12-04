package io.github.lorenzomp7.usageai

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant

/**
 * Impostazioni degli avvisi in più (B2, quarta tornata), fuori da Store: stesso file di preferenze «usageai», chiavi
 * proprie. Qui non ci sono credenziali (quelle restano in Store, cifrate con il Keystore).
 */
object AvvisiPiuPrefs {
    private const val RESERVE = "reserve_pct"
    private const val RESERVE_NOTIFIED = "reserve_notified"
    private const val ROOMY_ON = "roomy_on"
    private const val ROOMY_NOTIFIED = "roomy_notified"
    private const val MONDAY_ON = "monday_on"
    private const val MONDAY_LAST = "monday_last"
    private const val FORECAST_RANGES = "forecast_ranges"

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

    /** Mod. 58: avviso «molto spazio nella sessione» (spento di default, D10). */
    fun roomyOn(context: Context): Boolean = prefs(context).getBoolean(ROOMY_ON, false)

    fun setRoomyOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(ROOMY_ON, on).apply()
    }

    fun roomyNotified(context: Context): Set<String> = readSet(context, ROOMY_NOTIFIED)

    fun setRoomyNotified(context: Context, keys: Set<String>) = writeSet(context, ROOMY_NOTIFIED, keys)

    /** Mod. 44: riepilogo del lunedì (acceso di default, senza suono, D10). */
    fun mondayOn(context: Context): Boolean = prefs(context).getBoolean(MONDAY_ON, true)

    fun setMondayOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(MONDAY_ON, on).apply()
    }

    /** La settimana dell'ultimo riepilogo mandato («2026-W49»). */
    fun mondayLast(context: Context): String? = prefs(context).getString(MONDAY_LAST, null)

    fun setMondayLast(context: Context, week: String) {
        prefs(context).edit().putString(MONDAY_LAST, week).apply()
    }

    /** Mod. 55: intervalli della previsione calcolati nel controllo, per chiave della finestra: {"chiave": [p10, p90]}. */
    fun forecastRanges(context: Context): Map<String, Pair<Double, Double>> {
        val raw = prefs(context).getString(FORECAST_RANGES, null) ?: return emptyMap()
        val o = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyMap()
        return o.mapNotNull { (k, v) ->
            val a = v as? JsonArray ?: return@mapNotNull null
            val lo: Double = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            val hi: Double = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            if (lo.isFinite() && hi.isFinite()) k to (lo to hi) else null
        }.toMap()
    }

    fun forecastRange(context: Context, key: String): Pair<Double, Double>? = forecastRanges(context)[key]

    fun setForecastRanges(context: Context, ranges: Map<String, Pair<Double, Double>>) {
        val json = buildJsonObject {
            for ((k, r) in ranges.toSortedMap()) put(k, buildJsonArray { add(JsonPrimitive(r.first)); add(JsonPrimitive(r.second)) })
        }
        prefs(context).edit().putString(FORECAST_RANGES, json.toString()).apply()
    }
}

/** Avvisi in più, aggiunti a quelli del controllo in UsageWorker. Un errore qui non ferma mai il controllo. */
object AvvisiPiu {
    @Synchronized
    fun check(context: Context, windows: List<UsageWindow>, state: Map<String, WindowState>, now: Instant): List<Alert> {
        val out = mutableListOf<Alert>()
        val quiet: QuietHours = Store(context).quietHours
        // Finestre con un calo sospetto in corso (dropSince nello stato appena aggiornato dal controllo).
        val suspicious: Set<String> = state.filterValues { it.dropSince != null }.keys
        // Lo storico (mod. 21) si legge al massimo una volta per controllo, e solo se serve.
        var points: List<Punto>? = null
        fun punti(): List<Punto> = points ?: Storico.punti(context).also { points = it }
        runCatching {   // mod. 43: riserva settimanale
            val notified: Set<String> = AvvisiPiuPrefs.reserveNotified(context)
            val (alerts, next) = reserveAlerts(windows, AvvisiPiuPrefs.reserve(context), notified, now, suspicious = suspicious)
            if (next != notified) AvvisiPiuPrefs.setReserveNotified(context, next)
            out += alerts
        }.onFailure { DiagLog.internal(context, surfaceErrorLine(now, "Avvisi della riserva", it.javaClass.simpleName)) }
        runCatching {   // mod. 58: molto spazio nella sessione (spento: solo pulizia delle chiavi)
            val notified: Set<String> = AvvisiPiuPrefs.roomyNotified(context)
            val on: Boolean = AvvisiPiuPrefs.roomyOn(context)
            val (alerts, next) = roomyAlerts(if (on) windows else emptyList(), notified, now, quiet, suspicious = suspicious)
            if (next != notified) AvvisiPiuPrefs.setRoomyNotified(context, next)
            out += alerts
        }.onFailure { DiagLog.internal(context, surfaceErrorLine(now, "Avviso «molto spazio»", it.javaClass.simpleName)) }
        runCatching {   // mod. 44: riepilogo del lunedì (senza dati la settimana non si segna)
            if (AvvisiPiuPrefs.mondayOn(context)) {
                weeklySummaryDue(now, AvvisiPiuPrefs.mondayLast(context), quiet)?.let { week ->
                    weeklySummary(punti(), windows, now)?.let { a ->
                        AvvisiPiuPrefs.setMondayLast(context, week)
                        out += a
                    }
                }
            }
        }.onFailure { DiagLog.internal(context, surfaceErrorLine(now, "Riepilogo del lunedì", it.javaClass.simpleName)) }
        runCatching {   // mod. 55: intervallo della previsione, calcolato qui e letto dalla schermata
            val long: List<UsageWindow> = windows.filter { !it.isInfo && it.isLong && it.resetsAt != null && it.length != null }
            val ranges: Map<String, Pair<Double, Double>> =
                if (long.isEmpty()) emptyMap() else long.mapNotNull { w -> forecastRange(punti(), w, now)?.let { w.key to it } }.toMap()
            if (ranges != AvvisiPiuPrefs.forecastRanges(context)) AvvisiPiuPrefs.setForecastRanges(context, ranges)
        }.onFailure { DiagLog.internal(context, surfaceErrorLine(now, "Intervallo della previsione", it.javaClass.simpleName)) }
        return out
    }
}
