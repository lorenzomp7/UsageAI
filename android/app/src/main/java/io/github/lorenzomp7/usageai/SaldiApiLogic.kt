package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/*
 * Saldi prepagati delle API (mod. 47): Moonshot, xAI, DeepInfra e fal. Logica pura, senza Android; è la stessa
 * dell'app Windows (windows/usageai/providers/saldi_api.py, stessi testi).
 *
 * Una riga informativa «Saldo» per servizio, come DeepSeek: chiave «<id>:balance», testo in note e il numero
 * disponibile in amount (così vale la soglia «Saldo prepagato basso», nella valuta del saldo). Una sola chiamata per
 * servizio (D22). Nomi dei campi e passi dai plugin e dalla documentazione di CodexBar
 * (Sources/CodexBarCore/Resources/Plugins/{moonshot.ts,xai.js,deepinfra.js,fal.js} e docs/{moonshot,xai,deepinfra,fal}.md; MIT), senza codice
 * copiato. Le fixture in fixtures/{moonshot,xai,deepinfra,fal}/ sono costruite: da confermare con una registrazione.
 */

/** Moonshot: (url completo, chiave). «cn:» davanti alla chiave: api.moonshot.cn (come z.ai). */
fun moonshotTarget(credential: String): Pair<String, String> {
    val c = credential.trim()
    return if (c.lowercase().startsWith("cn:")) "https://api.moonshot.cn/v1/users/me/balance" to c.substring(3).trim()
    else "https://api.moonshot.ai/v1/users/me/balance" to c
}

/**
 * Moonshot: {code: 0, scode, status: true, data: {available_balance, voucher_balance, cash_balance}} (numeri).
 * [currency] è USD per api.moonshot.ai e CNY per api.moonshot.cn; cash_balance negativo = debito.
 */
fun moonshotBalance(json: String, currency: String): UsageWindow {
    fun changed() = ApiException("Risposta di Moonshot (API) cambiata.", formatChanged = true)
    fun num(e: JsonElement?): Double? {
        val p = e as? JsonPrimitive ?: return null
        if (p is JsonNull || p.isString || p.booleanOrNull != null) return null
        return p.doubleOrNull?.takeIf { it.isFinite() }
    }
    val root = runCatching { Json.parseToJsonElement(json.trim()) }.getOrNull() as? JsonObject ?: throw changed()
    val data = root["data"] as? JsonObject ?: throw changed()
    val codeP = root["code"] as? JsonPrimitive
    val statusP = root["status"] as? JsonPrimitive
    val code = codeP?.takeIf { it !is JsonNull && !it.isString && it.booleanOrNull == null }?.longOrNull ?: throw changed()
    val status = statusP?.takeIf { it !is JsonNull && !it.isString }?.booleanOrNull ?: throw changed()
    val available = num(data["available_balance"]) ?: throw changed()
    val cash = num(data["cash_balance"]) ?: throw changed()
    val voucher = num(data["voucher_balance"]) ?: throw changed()
    if (code != 0L || !status) throw ApiException("Moonshot (API) non ha dato il saldo questa volta.")
    var note = moneyText(available, currency)
    if (available <= 0.0) note += ": ricarica il credito"
    if (cash < 0.0) note += " · debito ${moneyText(-cash, currency)}"
    else if (voucher > 0.0) note += " (contanti ${moneyText(cash, currency)} · buoni ${moneyText(voucher, currency)})"
    return UsageWindow("moonshot", "moonshot:balance", "Saldo", 0.0, null, null, note = note, amount = available)
}

/**
 * xAI: «<team ID> <chiave di gestione>» (spazio o a capo) → (team, chiave); null se la forma è sbagliata o se il
 * team contiene «/» (o è «.» o «..»).
 */
fun xaiParts(credential: String): Pair<String, String>? {
    // rev. 6: gli stessi separatori di xai_parts su Windows, anche lo spazio indivisibile (NBSP)
    val parts = credential.trim().split(Regex("[ \\t\\r\\n\\f\\u000B\\u00A0]+")).filter { it.isNotEmpty() }
    if (parts.size != 2) return null
    val (team, key) = parts
    if ('/' in team || team == "." || team == "..") return null
    return team to key
}

/** xAI: total.val è una stringa di centesimi con il segno invertito (una ricarica di 10 $ = «-1000»). */
fun xaiBalance(json: String): UsageWindow {
    fun changed() = ApiException("Risposta di xAI (API) cambiata.", formatChanged = true)
    val root = runCatching { Json.parseToJsonElement(json.trim()) }.getOrNull() as? JsonObject ?: throw changed()
    val v = ((root["total"] as? JsonObject)?.get("val") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        ?: throw changed()
    if (!Regex("^-?\\d+(\\.\\d+)?$").matches(v)) throw changed()
    val raw = -v.toDouble() / 100.0
    if (!raw.isFinite()) throw changed()   // centinaia di cifre: toDouble dà infinito
    val balance = if (raw == 0.0) 0.0 else raw   // niente «-0,00 $»
    var note = moneyText(balance, "USD")
    if (balance <= 0.0) note += ": ricarica il credito"
    return UsageWindow("xai", "xai:balance", "Saldo", 0.0, null, null, note = note, amount = balance)
}

/**
 * DeepInfra: stripe_balance (negativo = credito) + recent (minimo 0); disponibile = max(0, −totale), un totale
 * positivo è «da pagare»; suspended e suspend_reason facoltativi.
 */
fun deepInfraBalance(json: String): UsageWindow {
    fun changed() = ApiException("Risposta di DeepInfra cambiata.", formatChanged = true)
    fun num(e: JsonElement?): Double? {
        val p = e as? JsonPrimitive ?: return null
        if (p is JsonNull || p.isString || p.booleanOrNull != null) return null
        return p.doubleOrNull?.takeIf { it.isFinite() }
    }
    val root = runCatching { Json.parseToJsonElement(json.trim()) }.getOrNull() as? JsonObject ?: throw changed()
    val stripe = num(root["stripe_balance"]) ?: throw changed()
    val recent = num(root["recent"]) ?: throw changed()
    val total = stripe + maxOf(0.0, recent)
    val available = maxOf(0.0, -total)
    var note = moneyText(available, "USD")
    if (total > 0.0) note += " · ${moneyText(total, "USD")} da pagare"
    else if (available <= 0.0) note += ": ricarica il credito"
    val suspended = (root["suspended"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
    if (suspended) {
        val reason = (root["suspend_reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
        note += if (reason.isNotEmpty()) " · sospeso: $reason" else " · sospeso"
    }
    return UsageWindow("deepinfra", "deepinfra:balance", "Saldo", 0.0, null, null, note = note, amount = available)
}

/**
 * fal: credits.current_balance (numero o stringa numerica) in credits.currency (3 lettere maiuscole, altrimenti
 * USD). Una risposta senza credits non dà il saldo: errore, mai 0.
 */
fun falBalance(json: String): UsageWindow {
    fun changed() = ApiException("Risposta di fal cambiata.", formatChanged = true)
    val root = runCatching { Json.parseToJsonElement(json.trim()) }.getOrNull() as? JsonObject ?: throw changed()
    val credits = root["credits"] as? JsonObject ?: throw ApiException("fal non ha dato il saldo questa volta.")
    val p = credits["current_balance"] as? JsonPrimitive
    val balance: Double = when {
        p == null || p is JsonNull -> null
        p.isString -> p.content.takeIf { Regex("^\\s*-?\\d+(?:\\.\\d+)?\\s*$").matches(it) }?.trim()?.toDouble()
            ?.takeIf { it.isFinite() }   // centinaia di cifre: toDouble dà infinito
        p.booleanOrNull != null -> null
        else -> p.doubleOrNull?.takeIf { it.isFinite() }
    } ?: throw changed()
    val c = (credits["currency"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val currency = if (c != null && Regex("^[A-Z]{3}$").matches(c)) c else "USD"
    var note = moneyText(balance, currency)
    if (balance <= 0.0) note += ": ricarica il credito"
    return UsageWindow("fal", "fal:balance", "Saldo", 0.0, null, null, note = note, amount = balance)
}
