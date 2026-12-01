package io.github.lorenzomp7.usageai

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

/** Frame gRPC-web vuoto: GetRemainingResets non ha parametri. */
val GROK_RESETS_BODY: ByteArray = byteArrayOf(0, 0, 0, 0, 0)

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
