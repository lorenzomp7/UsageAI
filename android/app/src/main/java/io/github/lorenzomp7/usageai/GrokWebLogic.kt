package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.time.ZoneId

/*
 * Mod. 53, parte B: Grok oltre ai crediti della CLI. Logica pura, senza Android; su Windows la stessa lettura è
 * in windows/usageai/providers/grok.py (stessi nomi in snake_case).
 *
 * Fonti (CodexBar, MIT, commit a26ca57; solo indirizzi, intestazioni e numeri dei campi, nessun codice copiato):
 * - reset dei limiti: GrokRemainingResetsFetcher.swift (GetRemainingResets, campo 10 ripetuto: 10 id, 20 concesso,
 *   30 scadenza) e i test GrokRemainingResetsFetcherTests.swift;
 * - uso per prodotto e saldo acquistato: GrokCreditsProxyFetcher.swift, docs/grok.md, GrokProductUsageTests.swift;
 * - percentuale da grok.com: GrokWebBillingFetcher.swift (GetGrokCreditsConfig) e i suoi test.
 * Le chiamate a grok.com usano lo stesso token della CLI (Bearer), mai i cookie. UsageAI legge soltanto: non
 * riscatta mai un reset (RedeemReset non si chiama) e gli id dei reset non escono da qui.
 */

/** Risposta di una chiamata gRPC-web: codice HTTP, corpo binario e, se ci sono, grpc-status e grpc-message delle intestazioni. */
data class GrpcWebResp(val status: Int, val body: ByteArray, val grpcStatus: String?, val grpcMessage: String?)

const val GROK_RESETS_URL = "https://grok.com/prod_mc_billing.ConsumerUiSvc/GetRemainingResets"
const val GROK_CREDITS_CONFIG_URL = "https://grok.com/grok_api_v2.GrokBuildBilling/GetGrokCreditsConfig"

/** Frame gRPC-web vuoto: GetRemainingResets non ha parametri. */
val GROK_RESETS_BODY: ByteArray = byteArrayOf(0, 0, 0, 0, 0)

/** Frame con exclude_legacy_monthly_usage = false (campo 1 varint 0): 00 00 00 00 02 08 00. */
val GROK_CREDITS_CONFIG_BODY: ByteArray = byteArrayOf(0, 0, 0, 0, 2, 0x08, 0x00)

/** Intestazioni delle chiamate a grok.com (come CodexBar): Bearer della CLI, mai Cookie. Lo User-Agent lo mette [Http]. */
fun grokWebHeaders(token: String): Map<String, String> = linkedMapOf(
    "Authorization" to "Bearer $token",
    "Origin" to "https://grok.com",
    "Referer" to "https://grok.com/?_s=usage",
    "Accept" to "*/*",
    "Content-Type" to "application/grpc-web+proto",
    "x-grpc-web" to "1",
    "x-user-agent" to "connect-es/2.1.1",
)

/**
 * Messaggi di una risposta gRPC-web come CodexBar: frame con flag 0x00 (dati) e 0x80 (trailer) e lunghezze valide;
 * un trailer con grpc-status ≠ 0 → ApiException. Senza frame di dati, se il primo byte è un tag protobuf valido
 * (campo > 0, tipo 0/1/2/5) il corpo intero vale come messaggio grezzo; altrimenti
 * ApiException("Risposta di Grok non leggibile."). Un frame di dati vuoto resta nella lista (vuoto).
 */
fun grokGrpcMessages(body: ByteArray): List<ByteArray> {
    val frames: List<Pair<Int, ByteArray>> = runCatching { grpcWebFrames(body) }.getOrNull()
        ?.takeIf { fs -> fs.all { it.first == 0x00 || it.first == 0x80 } } ?: emptyList()
    for ((flag, payload) in frames) {
        if (flag != 0x80) continue
        val status: Int? = grpcTrailers(payload)["grpc-status"]?.toIntOrNull()
        if (status != null && status != 0) throw ApiException("Grok ha risposto con un errore (gRPC $status).")
    }
    val data: List<ByteArray> = frames.filter { it.first == 0x00 }.map { it.second }
    if (data.isNotEmpty()) return data
    val first: Int = body.firstOrNull()?.toInt()?.and(0xFF) ?: throw ApiException("Risposta di Grok non leggibile.")
    if (first ushr 3 > 0 && (first and 7) in setOf(0, 1, 2, 5)) return listOf(body)
    throw ApiException("Risposta di Grok non leggibile.")
}

/**
 * Scadenze dei reset dei limiti ancora validi (dopo [now]), in ordine. Ogni messaggio non vuoto deve avere almeno un
 * campo 10 (un reset), altrimenti la risposta non è leggibile (ApiException). Un reset senza id o senza una scadenza
 * leggibile si scarta, come uno già scaduto. Gli id non escono mai da qui.
 */
fun grokResetExpiries(body: ByteArray, now: Instant): List<Instant> {
    // Secondi di un Timestamp protobuf (campo 1), solo nel campo valido di CodexBar (fra il 2023 e il 2036).
    fun seconds(m: ByteArray): Long? = runCatching { pbDecode(m) }.getOrNull()
        ?.firstOrNull { it.number == 1 && it.value is PbValue.Varint }
        ?.let { (it.value as PbValue.Varint).v }
        ?.takeIf { it in 1_700_000_000L..2_100_000_000L }
    val out = mutableListOf<Instant>()
    for (message in grokGrpcMessages(body)) {
        if (message.isEmpty()) continue   // frame di dati vuoto = nessun reset
        val records: List<ByteArray> = pbDecode(message)
            .filter { it.number == 10 && it.value is PbValue.Bytes }
            .map { (it.value as PbValue.Bytes).b }
        if (records.isEmpty()) throw ApiException("Risposta di Grok non leggibile.")
        for (record in records) {
            var hasId = false
            var expires: Long? = null
            for (f in pbDecode(record)) {
                val b: ByteArray = (f.value as? PbValue.Bytes)?.b ?: continue
                when (f.number) {
                    10 -> hasId = b.isNotEmpty()
                    30 -> expires = seconds(b)
                }
            }
            val exp: Instant = expires?.let { Instant.ofEpochSecond(it) } ?: continue
            if (hasId && exp.isAfter(now)) out += exp
        }
    }
    return out.sorted()
}

/**
 * Riga «Reset dei limiti disponibili: N (il primo scade il gg/mm)», come «codex:resets» (mod. 46): con [UsageWindow.expiresAt]
 * entra nell'avviso «Crediti in scadenza» (72 ore prima, interruttore esistente). Nessun reset → null.
 */
fun grokResetsWindow(expiries: List<Instant>, zone: ZoneId = ZoneId.systemDefault()): UsageWindow? {
    val first: Instant = expiries.minOrNull() ?: return null
    val t = first.atZone(zone)
    return UsageWindow("grok", "grok:resets", "Reset dei limiti disponibili", 0.0, null, null,
        note = "${expiries.size} (il primo scade il %02d/%02d)".format(t.dayOfMonth, t.monthValue), expiresAt = first)
}

/**
 * Cosa c'è nella risposta dei crediti della CLI oltre alla percentuale: [percentMissing] = la config c'è ma non si ricava
 * una percentuale con le stesse regole di Parsers.grok; [hasPeriod] = c'è una fine del periodo leggibile; [products] =
 * riga «Uso per prodotto»; [prepaid] = riga «Saldo acquistato».
 */
data class GrokProxyExtra(val percentMissing: Boolean, val hasPeriod: Boolean,
                          val products: UsageWindow?, val prepaid: UsageWindow?)

/** Mai eccezioni: un JSON rotto dà tutto falso/null (e Parsers.grok darà l'errore di sempre). */
fun grokProxyExtra(json: String): GrokProxyExtra {
    val none = GrokProxyExtra(false, false, null, null)
    val root: JsonObject = runCatching { Json.parseToJsonElement(json.trim()) as? JsonObject }.getOrNull() ?: return none
    val config: JsonObject = root["config"] as? JsonObject ?: return none

    // Numeri come Parsers.grok: niente booleani, niente NaN o infiniti (anche come stringhe).
    fun num(e: JsonElement?): Double? {
        val p = e as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        if (p.booleanOrNull != null && !p.isString) return null
        return p.doubleOrNull?.takeIf { it.isFinite() }
    }
    fun amount(e: JsonElement?): Double? = num((e as? JsonObject)?.get("val")) ?: num(e)

    val reported: Double? = num(config["creditUsagePercent"])
    var percent: Double? = reported
    for ((capKey, usedKey) in listOf("monthlyLimit" to "used", "onDemandCap" to "onDemandUsed")) {
        if (percent != null) break
        val cap = amount(config[capKey]); val used = amount(config[usedKey])
        if (cap != null && cap > 0 && used != null) percent = used / cap * 100
    }
    fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    val hasPeriod: Boolean = parseInstant(str((config["currentPeriod"] as? JsonObject)?.get("end"))) != null ||
        parseInstant(str(config["billingPeriodEnd"])) != null

    // Uso per prodotto (D4): solo con creditUsagePercent, ogni voce valida e somma entro 1 punto dal totale.
    val products: UsageWindow? = run {
        val total: Double = reported ?: return@run null
        val list = config["productUsage"] as? JsonArray ?: return@run null
        val shares = list.map { e ->
            val o = e as? JsonObject ?: return@run null
            val name = (o["product"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            val p = (o["usagePercent"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull && it.booleanOrNull == null }
                ?.doubleOrNull
            if (name.isNullOrEmpty() || p == null || !p.isFinite() || p < 0) return@run null
            name to p
        }
        if (shares.isEmpty() || kotlin.math.abs(shares.sumOf { it.second } - total) > 1.0) return@run null
        val shown = shares.filter { it.second > 0 }.sortedByDescending { it.second }
        if (shown.isEmpty()) return@run null
        UsageWindow("grok", "grok:prodotti", "Uso per prodotto", 0.0, null, null,
            note = shown.joinToString(" · ") { "${grokProductLabel(it.first)} ${grokShareText(it.second)}" })
    }

    // Saldo acquistato (D5): centesimi di USD, riga solo con un importo scritto (anche 0); {} (nessun acquisto mai
    // fatto), mancante, null, negativo o non valido = niente.
    val prepaid: UsageWindow? = run {
        val o = config["prepaidBalance"] as? JsonObject ?: return@run null
        val p = o["val"] as? JsonPrimitive ?: return@run null
        if (p is JsonNull) return@run null
        val cents: Long = if (p.isString) {
            p.content.takeIf { s -> s.isNotEmpty() && s.length <= 15 && s.all { it in '0'..'9' } }?.toLong()
        } else {
            p.doubleOrNull?.takeIf { p.booleanOrNull == null && it.isFinite() && it >= 0 && it <= 1e15 && it == kotlin.math.floor(it) }?.toLong()
        } ?: return@run null
        val usd: Double = cents / 100.0
        UsageWindow("grok", "grok:prepaid", "Saldo acquistato", 0.0, null, null, note = moneyText(usd, "USD"), amount = usd)
    }
    return GrokProxyExtra(percent == null, hasPeriod, products, prepaid)
}

/** Nome leggibile di un prodotto di Grok; un nome nuovo resta com'è, con uno spazio prima delle maiuscole interne. */
fun grokProductLabel(product: String): String = when (product) {
    "GrokChat" -> "App Grok"
    "GrokBuild" -> "Grok Build"
    "GrokImagine" -> "Imagine"
    "GrokAppBuilder" -> "App Builder"
    else -> buildString {
        val clean = product.filterNot { it.isISOControl() }.trim()
        clean.forEachIndexed { i, c ->
            if (i > 0 && c.isUpperCase() && clean[i - 1].isLowerCase()) append(' ')
            append(c)
        }
    }.take(20).trim()
}

/** «4%» se il valore è (quasi) intero, altrimenti con un decimale: «1,2%». */
fun grokShareText(v: Double): String =
    if (kotlin.math.abs(v - roundPct(v)) < 0.05) "${roundPct(v)}%" else "${fmtPct(v)}%"

/**
 * C'è un fixed32 nei campi o in un loro sottomessaggio, fino a 4 livelli sotto la config (come la scansione di
 * CodexBar). Un campo a lunghezza che non si decodifica come messaggio è una stringa o dei byte: si salta.
 */
internal fun grokHasFixed32(fields: List<PbField>, depth: Int = 0): Boolean = fields.any { f ->
    when (val v = f.value) {
        is PbValue.Fixed32 -> true
        is PbValue.Bytes -> depth < 4 && v.b.isNotEmpty() &&
            (runCatching { pbDecode(v.b) }.getOrNull()?.let { grokHasFixed32(it, depth + 1) } ?: false)
        else -> false
    }
}

/**
 * Percentuale dei crediti da GetGrokCreditsConfig (ripiego, D6), o null. Si adotta solo una percentuale scritta nella
 * risposta (campo 1 fixed32 della config, 0-100) o lo «zero implicito» di un periodo corrente attivo (un solo
 * messaggio, nessun fixed32 nella config né nei suoi sottomessaggi, campo 8.1 = 1 o 2, 8.2.1 ≤ adesso < 8.3.1).
 * Mai eccezioni.
 */
fun grokCreditsConfigPercent(body: ByteArray, now: Instant): Double? = runCatching {
    // Secondi di un Timestamp protobuf (campo 1), solo nel campo valido di CodexBar (fra il 2023 e il 2036).
    fun seconds(m: ByteArray): Long? = runCatching { pbDecode(m) }.getOrNull()
        ?.firstOrNull { it.number == 1 && it.value is PbValue.Varint }
        ?.let { (it.value as PbValue.Varint).v }
        ?.takeIf { it in 1_700_000_000L..2_100_000_000L }
    val messages: List<ByteArray> = grokGrpcMessages(body)
    val message: ByteArray = messages.firstOrNull { it.isNotEmpty() } ?: return@runCatching null
    val root: List<PbField> = pbDecode(message)
    val wrapped: ByteArray? = (root.firstOrNull { it.number == 1 }?.value as? PbValue.Bytes)?.b
    val config: List<PbField> = if (wrapped != null) pbDecode(wrapped) else root   // forma «piatta» senza la config intorno
    val percentField: PbValue.Fixed32? = config.firstOrNull { it.number == 1 && it.value is PbValue.Fixed32 }?.value as? PbValue.Fixed32
    if (percentField != null) {
        val f: Float = java.lang.Float.intBitsToFloat(percentField.v)
        return@runCatching if (f.isFinite() && f >= 0f && f <= 100f) f.toDouble() else null
    }
    // Zero implicito: proto3 non scrive lo zero, ma solo con un periodo corrente attivo.
    if (messages.size != 1) return@runCatching null
    if (grokHasFixed32(config)) return@runCatching null
    val period: List<PbField> = (config.firstOrNull { it.number == 8 }?.value as? PbValue.Bytes)?.b?.let { pbDecode(it) }
        ?: return@runCatching null
    val kind: Long? = (period.firstOrNull { it.number == 1 }?.value as? PbValue.Varint)?.v
    if (kind != 1L && kind != 2L) return@runCatching null
    val start: Long = (period.firstOrNull { it.number == 2 }?.value as? PbValue.Bytes)?.b?.let { seconds(it) }
        ?: return@runCatching null
    val end: Long = (period.firstOrNull { it.number == 3 }?.value as? PbValue.Bytes)?.b?.let { seconds(it) }
        ?: return@runCatching null
    if (start <= now.epochSecond && now.epochSecond < end) 0.0 else null
}.getOrNull()
