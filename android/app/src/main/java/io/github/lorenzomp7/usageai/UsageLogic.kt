package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Logica pura comune a tutti i servizi (niente Android).
 * È la stessa dell'app Windows: windows/usageai/core.py.
 */

class AuthException(message: String) : Exception(message)
/** [formatChanged]: la risposta è arrivata ma ha un formato che l'app non riconosce (es. Google l'ha cambiata). */
class ApiException(message: String, val status: Int = 0, val body: String = "", val formatChanged: Boolean = false) : Exception(message)

/** Accetta un header Cookie completo oppure il solo valore del cookie principale. */
fun cookieHeader(credential: String, defaultName: String): String {
    var c = credential.trim()
    if (c.lowercase().startsWith("cookie:")) c = c.substring(7).trim()
    return if ('=' in c) c else "$defaultName=$c"
}

val SHORT_WINDOW_MAX: Duration = Duration.ofHours(12)
private val NEW_WINDOW_TOLERANCE: Duration = Duration.ofMinutes(30)
private const val PACE_MIN_UTILIZATION = 20.0

val PROVIDER_NAMES = linkedMapOf(
    "claude" to "Claude",
    "codex" to "ChatGPT/Codex",
    "gemini" to "Gemini",
    "cursor" to "Cursor",
    "copilot" to "Copilot",
    "opencode" to "OpenCode",
    "amp" to "Amp",
    "windsurf" to "Windsurf",
    "perplexity" to "Perplexity",
    "grok" to "Grok",
    "mistral" to "Mistral",
    "openrouter" to "OpenRouter",
    "kimi" to "Kimi Code",
    "zai" to "z.ai",
    "deepseek" to "DeepSeek",
    "moonshot" to "Moonshot (API)",   // mod. 47: saldi prepagati delle API
    "xai" to "xAI (API)",
    "deepinfra" to "DeepInfra",
    "fal" to "fal",
)

data class UsageWindow(
    val provider: String,
    val key: String,
    val label: String,
    val utilization: Double,
    val resetsAt: Instant?,
    val length: Duration?,
    /** Riga solo informativa (crediti rimasti, reset disponibili…): niente percentuale né avvisi. */
    val note: String? = null,
    val vendorAtReset: Double? = null,     // mod. 56: previsione del servizio (oggi solo Claude, campo «pace»)
    val vendorRunsOutAt: Instant? = null,
    val vendorText: String? = null,
    val recentPerHour: Double? = null,   // mod. 54: ritmo recente (punti all'ora), calcolato dall'app
    val recentHours: Double? = null,     // mod. 54: ore vere coperte dal ritmo recente (per la frase)
    val workDays: Int = 7,               // mod. 3: giorni di uso a settimana (solo periodi lunghi)
    val amount: Double? = null,      // mod. 14: saldo prepagato (numero), solo righe informative
    val expiresAt: Instant? = null,  // mod. 52: scadenza dei crediti, solo righe informative
    val fetchedAt: Instant? = null,   // mod. 7: ora della lettura
) {
    val isInfo: Boolean get() = note != null
    val isLong: Boolean get() = length == null || length > SHORT_WINDOW_MAX
    val fullLabel: String get() = "${PROVIDER_NAMES[provider] ?: provider} · $label"
}

/** Ogni avviso si può accendere e spegnere singolarmente. */
data class AlertSettings(
    val shortEnabled: Boolean = true,      // soglie delle sessioni brevi
    val thresholdsShort: List<Int> = listOf(80),
    val longEnabled: Boolean = true,       // soglie di settimana / mese
    val thresholdsLong: List<Int> = listOf(50, 75, 90),
    val paceEnabled: Boolean = true,
    val paceMargin: Int = 10,
    val workDays: Int = 7,   // mod. 3: 7, 6 (lun-sab), 5 (lun-ven), 4 (lun-gio)
    val dailyEnabled: Boolean = true,   // quota giornaliera: 100% / giorni del periodo
    val forecastEnabled: Boolean = true,   // mod. 1: avviso «finisci prima del reset»
    val resetEnabled: Boolean = false,     // mod. 4: avviso di reset avvenuto, spento di default
    val unusedEnabled: Boolean = false,    // mod. 5: avviso di quota non usata (spento di default)
    val unusedLongHours: Int = 12,
    val unusedLongPct: Int = 40,
    val unusedShortMinutes: Int = 60,
    val unusedShortPct: Int = 50,
)

data class WindowState(
    val resetsAt: String? = null,
    val notified: List<Int> = emptyList(),
    val paceNotified: Boolean = false,
    // Quota giornaliera: giorno di calendario (locale) e valore all'inizio di quel giorno.
    val day: String? = null,
    val dayStart: Double? = null,
    val dayNotified: Boolean = false,
    val lastUtil: Double? = null,
    val forecastNotified: Boolean = false, // mod. 1: avviso di previsione già dato in questa finestra
    val paceEarly: Boolean = false,        // mod. 1: il ritmo ha avvisato quando la previsione non era calcolabile
    val samples: List<Sample> = emptyList(),   // mod. 54: storico breve
    val resetAlerted: String? = null,      // mod. 4: resetsAt della finestra il cui reset è già stato avvisato
    val unusedNotified: Boolean = false,   // mod. 5
    val dropSince: String? = null,         // ISO: da quando dura un calo sospetto prima del reset (null = nessuno)
    val dropLast: String? = null,          // ISO: ultima lettura sospetta del calo (per i buchi oltre DROP_MAX_GAP)
)

data class Alert(val key: String, val title: String, val text: String, val critical: Boolean = false)

// ---------- utilità ----------

/** Grammatica di [parseInstant], compilata una volta (la stessa di _DATA_ORA in core.py). */
private val ISO_DATA_ORA = Regex("([0-9]{4})-([0-9]{2})-([0-9]{2})(?:[T ]([0-9]{2}):([0-9]{2})(?::([0-9]{2})(?:\\.([0-9]{1,9}))?)?)?" +
    "(Z|[+-][0-9]{2}(?::?[0-9]{2})?)?")

/**
 * Data e ora ISO 8601 → Instant; null se non lo è. Rev. 6 (revisione di B1, punto 3): la stessa grammatica di
 * core.parse_datetime su Windows, per avere lo stesso risultato sulle due app: data AAAA-MM-GG; poi, facoltative,
 * l'ora («T» o spazio, HH:MM, :SS, da 1 a 9 decimali, tenuti fino ai microsecondi) e il fuso («Z», ±HH, ±HHMM,
 * ±HH:MM fino a ±18:00). Senza fuso = UTC, solo il giorno = mezzanotte UTC (expires_at dei reset di Codex,
 * endsAt/renewAt di OpenCode, periodo di Grok). Niente «z» minuscola, virgola decimale, forme compatte o settimane.
 */
fun parseInstant(value: String?): Instant? {
    if (value.isNullOrBlank()) return null
    val m = ISO_DATA_ORA.matchEntire(value.trim()) ?: return null
    val g = m.groupValues
    val zona = g[8]
    var offset: ZoneOffset = ZoneOffset.UTC
    if (zona.isNotEmpty() && zona != "Z") {
        val mm = if (zona.length > 3) zona.takeLast(2).toInt() else 0
        val minuti = zona.substring(1, 3).toInt() * 60 + mm
        if (mm > 59 || minuti > 18 * 60) return null
        offset = ZoneOffset.ofTotalSeconds((if (zona[0] == '-') -1 else 1) * minuti * 60)
    }
    fun n(s: String) = if (s.isEmpty()) 0 else s.toInt()
    val micro = (g[7] + "000000").take(6).toInt()
    return runCatching {   // 30 febbraio, 24:00, anno 0…
        if (g[1].toInt() < 1) null
        else LocalDateTime.of(g[1].toInt(), g[2].toInt(), g[3].toInt(), n(g[4]), n(g[5]), n(g[6]), micro * 1000)
            .toInstant(offset)
    }.getOrNull()
}

fun windowLabel(length: Duration?): String {
    if (length == null) return "Periodo"
    val hours = length.seconds / 3600.0
    return when {
        abs(hours - 5) < 0.1 -> "Sessione 5 ore"
        abs(hours - 24 * 7) < 1 -> "Settimana"
        hours in (27.0 * 24)..(32.0 * 24) -> "Mese"
        hours < 48 -> "Finestra ${hours.roundToInt()} ore"
        else -> "Finestra ${(hours / 24).roundToInt()} giorni"
    }
}

/** Durata del periodo mensile che finisce in [end] (stesso giorno del mese prima, o l'ultimo disponibile). */
fun monthLengthEndingAt(end: Instant): Duration {
    val z = end.atZone(java.time.ZoneOffset.UTC)
    return Duration.between(z.minusMonths(1), z)
}

/**
 * % che avresti usato a ritmo costante. Con meno di 7 giorni di uso (periodi lunghi) conta solo il tempo
 * dei giorni di uso: tempo di uso passato / tempo di uso del periodo (mod. 3).
 */
fun expectedUtilization(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Double? {
    val reset = w.resetsAt ?: return null
    val len = w.length ?: return null
    if (len.isZero || len.isNegative) return null
    if (w.isLong && w.workDays < 7) {
        val start: Instant = reset.minus(len)
        val total: Long = workMillis(start, reset, w.workDays, zone)
        if (total <= 0L) return null
        val done: Double = workMillis(start, now, w.workDays, zone).toDouble()
        return (done / total).coerceIn(0.0, 1.0) * 100.0
    }
    val remaining = Duration.between(now, reset).toMillis().toDouble()
    return (1.0 - remaining / len.toMillis()).coerceIn(0.0, 1.0) * 100.0
}

/** Riserva o deficit sul ritmo costante (mod. 2): «in deficit di 20% (ideale 50%)». */
fun paceText(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String? {
    val exp = expectedUtilization(w, now, zone) ?: return null
    val diff = w.utilization - exp
    return when {
        diff > 2 -> "in deficit di ${roundPct(diff)}% (ideale ${roundPct(exp)}%)"
        diff < -2 -> "in riserva di ${roundPct(-diff)}% (ideale ${roundPct(exp)}%)"
        else -> "in linea (ideale ${roundPct(exp)}%)"
    }
}

internal val DAYS_IT = listOf("lun", "mar", "mer", "gio", "ven", "sab", "dom")

fun formatReset(resetsAt: Instant?, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
    if (resetsAt == null) return "nessuna finestra attiva"
    val secs = Duration.between(now, resetsAt).seconds
    if (secs <= 0) return "reset in corso"
    val hours = secs / 3600
    val minutes = (secs % 3600) / 60
    val t = resetsAt.atZone(zone)
    val day = DAYS_IT[t.dayOfWeek.value - 1]
    val whenText = if (hours >= 24 * 6) "%s %02d/%02d %02d:%02d".format(day, t.dayOfMonth, t.monthValue, t.hour, t.minute)
    else "%s %02d:%02d".format(day, t.hour, t.minute)
    return if (hours >= 24) "reset $whenText (tra ${hours / 24} g ${hours % 24} h)"
    else "reset $whenText (tra $hours h $minutes min)"
}

internal fun sameWindow(oldIso: String?, new: Instant?): Boolean {
    val old = parseInstant(oldIso)
    if (old == null || new == null) return old == null && new == null
    return abs(Duration.between(old, new).toMillis()) <= NEW_WINDOW_TOLERANCE.toMillis()
}

private fun pct(v: Double) = roundPct(v).toString()

private const val MIN_DAYS_FOR_DAILY_QUOTA = 2.0

/**
 * Percentuale utilizzabile al giorno: 100% / giorni del periodo (settimana = 14,29%).
 * Con meno di 7 giorni di uso (mod. 3) i giorni sono quelli di uso contati sul calendario del periodo
 * (tempo di uso / 1 giorno): settimana lun-ven = 20%, un mese con 22 giorni feriali = 4,55%.
 */
fun dailyQuota(w: UsageWindow, zone: ZoneId = ZoneId.systemDefault()): Double? {
    val len = w.length ?: return null
    if (!w.isLong) return null
    val reset: Instant? = w.resetsAt
    val days: Double = if (w.workDays < 7 && reset != null) {
        workMillis(reset.minus(len), reset, w.workDays, zone) / 86_400_000.0
    } else len.toMillis() / 86_400_000.0 * w.workDays / 7.0
    return if (days >= MIN_DAYS_FOR_DAILY_QUOTA) 100.0 / days else null
}

fun usedToday(w: UsageWindow, ws: WindowState?): Double? =
    ws?.dayStart?.let { (w.utilization - it).coerceAtLeast(0.0) }

/** Un decimale con la virgola, .5 per eccesso sui decimi (come fmt_pct in core.py). */
fun fmtPct(v: Double): String {
    if (!v.isFinite()) return "0,0"
    val t: Long = kotlin.math.floor(v * 10.0 + 0.5).toLong()
    val a: Long = kotlin.math.abs(t)
    return (if (t < 0) "-" else "") + "${a / 10},${a % 10}"
}

fun todayText(w: UsageWindow, ws: WindowState?): String? {
    val quota = dailyQuota(w) ?: return null
    val used = usedToday(w, ws) ?: return null
    val left = quota - used
    val tail = if (left >= 0) "restano ${fmtPct(left)} punti" else "oltre di ${fmtPct(-left)} punti"
    return "oggi +${fmtPct(used)}% su ${fmtPct(quota)}% al giorno ($tail)"
}

/** Aggiorna il valore di inizio giornata. Base del giorno = ultimo valore visto il giorno prima. */
private fun updateDay(ws: WindowState, old: WindowState?, newWindow: Boolean, w: UsageWindow, today: String): WindowState {
    val u = w.utilization
    val next = when {
        old == null -> ws.copy(day = today, dayStart = u, dayNotified = false)
        newWindow -> ws.copy(day = today, dayStart = 0.0, dayNotified = old.day == today && old.dayNotified)
        old.day != today -> ws.copy(day = today, dayStart = minOf(old.lastUtil ?: u, u), dayNotified = false)
        else -> {
            val start = old.dayStart
            ws.copy(day = old.day, dayStart = if (start == null || u < start) u else start, dayNotified = old.dayNotified)
        }
    }
    return next.copy(lastUtil = u)
}

/**
 * Calo vero accettato (dura più di 60 minuti): da qui in poi è come una finestra nuova. Restano avvisate solo le
 * soglie fino al valore attuale; previsione, ritmo e quota non usata si riarmano; i campioni del consumo di prima
 * si buttano (il ritmo recente non deve vedere il salto). Restano quota di oggi e avviso di reset. Come accept_drop
 * in core.py.
 */
fun acceptDrop(ws: WindowState, utilization: Double): WindowState = ws.copy(
    notified = ws.notified.filter { it <= utilization }, forecastNotified = false, paceNotified = false,
    paceEarly = false, unusedNotified = false, samples = emptyList(), dropSince = null, dropLast = null,
)

/**
 * Decide le notifiche. Ogni soglia scatta una volta sola per finestra.
 * Lo stato dei servizi assenti da [windows] resta com'è.
 */
fun evaluate(
    windows: List<UsageWindow>,
    settings: AlertSettings,
    state: Map<String, WindowState>,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
): Pair<List<Alert>, Map<String, WindowState>> {
    val alerts = mutableListOf<Alert>()
    val newState = state.toMutableMap()
    val today = now.atZone(zone).toLocalDate().toString()

    for (w in windows) {
        if (w.isInfo) continue
        val old = state[w.key]
        val newWindow = old == null || !sameWindow(old.resetsAt, w.resetsAt)
        // Calo sospetto nella stessa finestra prima del reset (risposta difettosa, es. 0% per un momento): lo stato
        // resta quello di prima, senza campione, quota di oggi né avvisi. Così il ritmo e la previsione non si
        // riarmano (niente secondo «stai andando troppo veloce» al controllo dopo), la quota di oggi non riparte
        // da 0 e l'ultimo consumo vero resta per riconoscere le letture difettose di seguito (mod. 4 e 5).
        // L'avviso di reset qui non può scattare: stessa finestra e reset non ancora passato.
        // Se il calo dura più di 60 minuti (dropSince) è vero e si accetta, tranne nell'ultima ora prima del reset;
        // un buco di più di 30 minuti tra due letture sospette (dropLast) fa ripartire il conto.
        var accepted = false
        if (old != null && !newWindow && dropBeforeReset(w, old, now)) {
            val since: Instant? = parseInstant(old.dropSince)
            val last: Instant? = parseInstant(old.dropLast) ?: since
            if (since == null || last == null || Duration.between(last, now) > DROP_MAX_GAP) {
                newState[w.key] = old.copy(dropSince = now.toString(), dropLast = now.toString())
                continue
            }
            val oldReset: Instant = parseInstant(old.resetsAt)!!   // non null: lo controlla dropBeforeReset
            if (Duration.between(since, now) < DROP_ACCEPT_AFTER ||
                Duration.between(now, oldReset) <= DROP_HOLD_BEFORE_RESET
            ) {
                newState[w.key] = old.copy(dropLast = now.toString())
                continue
            }
            accepted = true
        }
        var ws = when {
            newWindow -> WindowState(resetsAt = w.resetsAt?.toString())
            accepted -> acceptDrop(old!!, w.utilization)   // calo vero: come una finestra nuova
            else -> old!!.copy(dropSince = null, dropLast = null)   // lettura normale
        }
        ws = ws.copy(samples = addSample(ws.samples, now, w.utilization, w.isLong))   // mod. 54
        val wf: UsageWindow = enrichWindow(w, ws, settings.workDays, now, zone)        // mod. 3 e 54
        ws = updateDay(ws, old, newWindow, w, today)

        // Avviso di reset avvenuto (mod. 4): una volta per reset, anche dopo un riavvio
        if (old != null) {
            if (newWindow) ws = ws.copy(resetAlerted = old.resetAlerted)
            if (settings.resetEnabled) resetAlert(w, old, now)?.let { alerts += it; ws = ws.copy(resetAlerted = old.resetsAt) }
        }

        val thresholds = when {
            w.isLong -> if (settings.longEnabled) settings.thresholdsLong else emptyList()
            else -> if (settings.shortEnabled) settings.thresholdsShort else emptyList()
        }
        val crossed = thresholds.filter { w.utilization >= it && it !in ws.notified }.sorted()
        if (crossed.isNotEmpty()) {
            alerts += Alert(
                key = w.key,
                title = "${w.fullLabel}: ${pct(w.utilization)}% (soglia ${crossed.last()}%)",
                text = formatReset(w.resetsAt, now),
            )
            ws = ws.copy(notified = (ws.notified + crossed).toSortedSet().toList())
        }

        // Il ritmo aveva già avvisato in questo sforamento (prima di questo controllo) quando la previsione era
        // calcolabile: la previsione non si aggiunge. Se aveva avvisato a inizio periodo (previsione non ancora
        // calcolabile, paceEarly), la previsione può ancora arrivare.
        val paceAlreadyNotified: Boolean = settings.paceEnabled && ws.paceNotified && !ws.paceEarly
        var paceAlert: Alert? = null
        if (w.isLong && settings.paceEnabled) {
            val exp = expectedUtilization(wf, now, zone)
            if (exp != null) {
                val ahead = w.utilization - exp
                if (ahead > settings.paceMargin && w.utilization >= PACE_MIN_UTILIZATION && !ws.paceNotified) {
                    paceAlert = Alert(
                        key = w.key + ":pace",
                        title = "${w.fullLabel}: stai andando troppo veloce",
                        text = "Hai usato ${pctArticolo(roundPct(w.utilization))}, a ritmo costante saresti " +
                            "${pctAl(roundPct(exp))}. ${formatReset(w.resetsAt, now)}",
                    )
                    ws = ws.copy(paceNotified = true, paceEarly = forecast(wf, now, zone) == null)
                } else if (ahead <= 0) {
                    ws = ws.copy(paceNotified = false, paceEarly = false)
                }
            }
        }

        // Previsione di esaurimento (mod. 1): solo oltre 100% + il margine del ritmo.
        // Quando parte, segna come avvisato anche il ritmo: si riarma quando torni in linea.
        var forecastA: Alert? = null
        if (settings.forecastEnabled && w.isLong && !ws.forecastNotified && !paceAlreadyNotified) {
            forecastA = forecastAlert(wf, now, zone, settings.paceMargin)
            if (forecastA != null) ws = ws.copy(forecastNotified = true, paceNotified = true, paceEarly = false)
        }
        // Niente doppioni: se scattano insieme, parte solo la previsione.
        if (paceAlert != null && forecastA == null) alerts += paceAlert
        if (forecastA != null) alerts += forecastA

        val quota = dailyQuota(wf, zone)
        val used = usedToday(w, ws)
        if (settings.dailyEnabled && quota != null && used != null && used > quota + 0.05 && !ws.dayNotified) {
            val days = roundPct(100.0 / quota)   // gli stessi giorni del calcolo della quota
            val daysText = if (wf.workDays < 7) "$days giorni di uso" else "$days giorni"
            alerts += Alert(
                key = w.key + ":day",
                title = "${w.fullLabel}: superata la quota di oggi",
                text = "Oggi hai usato ${fmtPct(used)} punti, la quota giornaliera è ${fmtPct(quota)}% " +
                    "(100% / $daysText). Ora sei ${pctAl(roundPct(w.utilization))}.",
            )
            ws = ws.copy(dayNotified = true)
        }

        // Quota non usata prima del reset (mod. 5): una volta per finestra, in fondo così vede l'avviso di
        // previsione di questo stesso controllo, e mai se al ritmo attuale la finestra finisce prima del reset
        // (previsione propria o del servizio, mod. 1/56). Le letture con un calo sospetto prima del reset non
        // arrivano qui (stato fermo, sopra); un calo che dura più di 60 minuti è vero e vale come gli altri.
        if (settings.unusedEnabled && !ws.unusedNotified && !ws.forecastNotified &&
            forecast(wf, now, zone)?.runsOutAt == null
        ) {
            unusedAlert(w, now, settings, zone)?.let { alerts += it; ws = ws.copy(unusedNotified = true) }
        }
        newState[w.key] = ws
    }
    return alerts to newState
}

/** "50, 75 90" -> [50, 75, 90]. Lancia IllegalArgumentException se non valido. */
fun parseThresholds(text: String): List<Int> {
    val parts = text.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }
    val values = parts.map {
        it.toIntOrNull() ?: throw IllegalArgumentException("«$it» non è un numero intero")
    }.toSortedSet().toList()
    require(values.all { it in 1..100 }) { "Le soglie devono stare tra 1 e 100" }
    return values
}

// ---------- serializzazione (SharedPreferences) ----------

private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull

fun stateToJson(state: Map<String, WindowState>): String = buildJsonObject {
    for ((k, v) in state) {
        put(k, buildJsonObject {
            put("resets_at", v.resetsAt)
            put("notified", buildJsonArray { v.notified.forEach { add(JsonPrimitive(it)) } })
            put("pace_notified", v.paceNotified)
            put("day", v.day)
            put("day_start", v.dayStart)
            put("day_notified", v.dayNotified)
            put("last_util", v.lastUtil)
            put("forecast_notified", v.forecastNotified)
            put("pace_early", v.paceEarly)
            put("samples", samplesToJson(v.samples))
            put("reset_alerted", v.resetAlerted)
            put("unused_notified", v.unusedNotified)
            put("drop_since", v.dropSince)
            put("drop_last", v.dropLast)
        })
    }
}.toString()

fun stateFromJson(json: String?): Map<String, WindowState> {
    if (json.isNullOrBlank()) return emptyMap()
    val root = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return emptyMap()
    return root.mapNotNull { (k0, v) ->
        val o = v as? JsonObject ?: return@mapNotNull null
        val k = if (':' in k0) k0 else "claude:$k0"   // versione 1: solo Claude, chiavi senza prefisso
        k to WindowState(
            resetsAt = o.str("resets_at"),
            notified = (o["notified"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull } ?: emptyList(),
            paceNotified = (o["pace_notified"] as? JsonPrimitive)?.booleanOrNull ?: false,
            day = o.str("day"),
            dayStart = (o["day_start"] as? JsonPrimitive)?.doubleOrNull,
            dayNotified = (o["day_notified"] as? JsonPrimitive)?.booleanOrNull ?: false,
            lastUtil = (o["last_util"] as? JsonPrimitive)?.doubleOrNull,
            // Stato salvato prima della previsione: parte da pace_notified, così l'aggiornamento non manda un avviso in più.
            forecastNotified = (o["forecast_notified"] as? JsonPrimitive)?.booleanOrNull
                ?: ((o["pace_notified"] as? JsonPrimitive)?.booleanOrNull ?: false),
            paceEarly = (o["pace_early"] as? JsonPrimitive)?.booleanOrNull ?: false,
            samples = samplesFromJson(o["samples"]),
            resetAlerted = o.str("reset_alerted"),
            unusedNotified = (o["unused_notified"] as? JsonPrimitive)?.booleanOrNull ?: false,
            dropSince = o.str("drop_since"),
            dropLast = o.str("drop_last"),
        )
    }.toMap()
}

fun windowsToJson(windows: List<UsageWindow>): String = buildJsonArray {
    for (w in windows) {
        add(buildJsonObject {
            put("provider", w.provider)
            put("key", w.key)
            put("label", w.label)
            put("utilization", w.utilization)
            put("resets_at", w.resetsAt?.toString())
            put("length_s", w.length?.seconds)
            put("note", w.note)
            put("vendor_at_reset", w.vendorAtReset)
            put("vendor_runs_out_at", w.vendorRunsOutAt?.toString())
            put("vendor_text", w.vendorText)
            put("recent_per_hour", w.recentPerHour)
            put("recent_hours", w.recentHours)
            put("work_days", w.workDays)
            put("amount", w.amount?.takeIf { it.isFinite() })   // mod. 14
            put("expires_at", w.expiresAt?.toString())   // mod. 52
            put("fetched_at", w.fetchedAt?.toString())   // mod. 7
        })
    }
}.toString()

fun windowsFromJson(json: String?): List<UsageWindow> {
    if (json.isNullOrBlank()) return emptyList()
    val arr = runCatching { Json.parseToJsonElement(json) as? JsonArray }.getOrNull() ?: return emptyList()
    return arr.mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        UsageWindow(
            provider = o.str("provider") ?: return@mapNotNull null,
            key = o.str("key") ?: return@mapNotNull null,
            label = o.str("label") ?: "",
            utilization = (o["utilization"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null,
            resetsAt = parseInstant(o.str("resets_at")),
            length = (o["length_s"] as? JsonPrimitive)?.longOrNull?.let { Duration.ofSeconds(it) },
            note = o.str("note"),
            vendorAtReset = (o["vendor_at_reset"] as? JsonPrimitive)?.doubleOrNull,
            vendorRunsOutAt = parseInstant(o.str("vendor_runs_out_at")),
            vendorText = o.str("vendor_text"),
            recentPerHour = (o["recent_per_hour"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() },
            recentHours = (o["recent_hours"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it > 0.0 },
            workDays = (o["work_days"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 4..7 } ?: 7,
            amount = (o["amount"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() },   // mod. 14
            expiresAt = parseInstant(o.str("expires_at")),   // mod. 52
            fetchedAt = parseInstant(o.str("fetched_at")),   // mod. 7
        )
    }
}

fun mapToJson(map: Map<String, String>): String = buildJsonObject {
    for ((k, v) in map) put(k, v)
}.toString()

fun mapFromJson(json: String?): Map<String, String> {
    if (json.isNullOrBlank()) return emptyMap()
    val o = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return emptyMap()
    return o.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap()
}
