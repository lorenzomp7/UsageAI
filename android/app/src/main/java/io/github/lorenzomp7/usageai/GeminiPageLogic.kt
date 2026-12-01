package io.github.lorenzomp7.usageai

import java.net.URI
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/*
 * Mod. 42: Gemini di riserva, letto dal testo della pagina gemini.google.com/usage (logica pura, solo Android).
 *
 * Riferimento: AIUsage (CLAUDE.md, Parsers.kt): il testo della pagina si divide ai titoli «Current usage» e
 * «Weekly limit»; il reset si legge in più formulazioni. DA CONFERMARE con il testo vero della pagina (una
 * registrazione dell'utente, in italiano e in inglese): i titoli italiani («Utilizzo attuale», «Limite
 * settimanale»), le parole «left/rimanente» e le formulazioni dei reset sono ipotesi tolleranti, non verificate.
 * La pagina si carica con hl=en per avere i titoli inglesi (anche questo da verificare).
 */

/**
 * La query interna ha fallito in un modo per cui vale la pena leggere la pagina: risposta con un formato non
 * riconosciuto ([formatChanged]) o rifiutata con un 4xx (firma cambiata). Non per 429, 5xx, rete o un account
 * che semplicemente non riporta limiti («Questo account Google non riporta limiti…»).
 */
fun geminiPageFallbackWanted(status: Int, formatChanged: Boolean): Boolean =
    formatChanged || (status in 400..499 && status != 429)

/** Dopo un tentativo dalla pagina fallito, il prossimo non prima di un'ora (la WebView è pesante). */
const val GEMINI_PAGE_RETRY_MS = 60 * 60 * 1000L

fun geminiPageAttemptDue(lastFailedMs: Long, nowMs: Long): Boolean =
    lastFailedMs <= 0 || nowMs < lastFailedMs || nowMs - lastFailedMs >= GEMINI_PAGE_RETRY_MS

/** La pagina è pronta: ha un titolo noto e almeno una percentuale. */
fun geminiPageReady(text: String): Boolean {
    val low = text.lowercase()
    val titles = listOf("current usage", "weekly limit", "utilizzo attuale", "limite settimanale")
    return titles.any { it in low } && Regex("""\d{1,3}(?:[.,]\d+)?\s*%""").containsMatchIn(text)
}

/** L'URL finale è la pagina di accesso di Google: i cookie non valgono più. */
fun geminiPageNeedsLogin(finalUrl: String): Boolean =
    runCatching { URI(finalUrl).host?.lowercase() == "accounts.google.com" }.getOrDefault(false)

/**
 * La pagina è finita fuori da gemini.google.com ma non sull'accesso (es. consent.google.com, il consenso ai
 * cookie): non dice niente sui consumi, quindi resta l'errore della query.
 */
fun geminiPageElsewhere(finalUrl: String): Boolean {
    val host = runCatching { URI(finalUrl).host?.lowercase() }.getOrNull() ?: return true
    return host != "gemini.google.com" && host != "accounts.google.com"
}

/**
 * Due finestre (sessione e settimana) con le stesse chiavi ed etichette della query, così gli avvisi continuano,
 * più la riga informativa «Fonte: letto dalla pagina». Nessuna percentuale riconosciuta → [ApiException].
 */
fun parseGeminiPage(text: String, now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<UsageWindow> {
    val pct = Regex("""(\d{1,3}(?:[.,]\d+)?)\s*%""")
    val leftWords = Regex("""\b(left|remaining|rimanent[ei]|disponibil[ei])\b""", RegexOption.IGNORE_CASE)
    val low = text.lowercase()
    data class Part(val at: Int, val key: String, val label: String, val length: Duration)
    fun first(vararg titles: String): Int? = titles.map { low.indexOf(it) }.filter { it >= 0 }.minOrNull()
    val parts = listOfNotNull(
        first("current usage", "utilizzo attuale")?.let { Part(it, "gemini:gxu_five_hourly", "Sessione 5 ore", Duration.ofHours(5)) },
        first("weekly limit", "limite settimanale")?.let { Part(it, "gemini:gxu_weekly", "Settimana", Duration.ofDays(7)) },
    ).sortedBy { it.at }
    val found = mutableMapOf<String, UsageWindow>()
    parts.forEachIndexed { i, part ->
        val section = text.substring(part.at, parts.getOrNull(i + 1)?.at ?: text.length)
        val lines = section.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val idx = lines.indexOfFirst { pct.containsMatchIn(it) }
        if (idx < 0) return@forEachIndexed
        val line = lines[idx]
        val m = pct.find(line) ?: return@forEachIndexed
        val value = m.groupValues[1].replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@forEachIndexed
        // «left» sulla stessa riga; se la riga è solo il numero, anche sulla riga breve subito dopo (da confermare).
        val onlyNumber = line.removeRange(m.range).isBlank()
        val left = leftWords.containsMatchIn(line) ||
            (onlyNumber && lines.getOrNull(idx + 1)?.let { it.length <= 30 && leftWords.containsMatchIn(it) } == true)
        val used = (if (left) 100.0 - value else value).coerceIn(0.0, 100.0)
        val resetLine = lines.firstOrNull { l ->
            val ll = l.lowercase()
            "reset" in ll || "si azzera" in ll || "ripristin" in ll
        }
        found[part.key] = UsageWindow("gemini", part.key, part.label, used,
            resetLine?.let { parseGeminiReset(it, now, zone) }, part.length)
    }
    val out = listOfNotNull(found["gemini:gxu_five_hourly"], found["gemini:gxu_weekly"])
    if (out.isEmpty()) throw ApiException("La pagina dei consumi di Gemini è cambiata.")
    return out + UsageWindow("gemini", "gemini:source", "Fonte", 0.0, null, null, note = "letto dalla pagina")
}

/**
 * Ora del reset da una riga della pagina (formulazioni proposte, da confermare sul testo vero):
 * relativa («in 3 hours 20 minutes», «in 45 min», «tra 3 ore e 20 minuti»), ora («at 3:45 PM», «alle 15:45»,
 * alla prossima occorrenza), giorno e ora («on Monday at 9:00 AM», «lunedì alle 9:00», «tomorrow at 9:00»,
 * «domani alle 9»). Una data con il mese o «gg/mm», o niente di riconoscibile → null (meglio nessun reset che
 * uno sbagliato).
 */
fun parseGeminiReset(text: String, now: Instant, zone: ZoneId): Instant? {
    val low = text.lowercase()
    Regex("""\b(in|tra|fra)\s+\d""").find(low)?.let { start ->
        val part = Regex("""(\d+)\s*(days?|giorn[oi]|hours?|hrs?|h|or[ae]|minutes?|mins?|minut[oi]|m)\b""")
        var total = 0.0   // secondi: un numero enorme (D10) dà un reset ignoto, mai un'eccezione
        for (p in part.findAll(low.substring(start.range.first))) {
            val n = p.groupValues[1].toDoubleOrNull() ?: continue
            val unit = p.groupValues[2]
            total += n * when {
                unit.startsWith("d") || unit.startsWith("giorn") -> 86_400
                unit.startsWith("h") || unit.startsWith("or") -> 3_600
                else -> 60
            }
        }
        if (total > 0.0) return safePlusSeconds(now, total)
    }
    val words = Regex("""[\p{L}']+""").findAll(low).map { it.value }.toSet()
    val months = setOf("jan", "january", "feb", "february", "mar", "march", "apr", "april", "may", "jun", "june",
        "jul", "july", "aug", "august", "sep", "sept", "september", "oct", "october", "nov", "november", "dec",
        "december", "gen", "gennaio", "febbraio", "marzo", "aprile", "mag", "maggio", "giu", "giugno", "lug", "luglio",
        "ago", "agosto", "set", "settembre", "ott", "ottobre", "novembre", "dic", "dicembre")
    if (words.any { it in months } || Regex("""\d{1,2}/\d{1,2}""").containsMatchIn(low)) return null
    // Ora: con i minuti, con AM/PM, oppure dopo «at», «alle», «all'» o «ore».
    val time = Regex("""\b(\d{1,2})(?:[:.](\d{2}))?\s*(?:([ap])\.?\s?m\b\.?)?""").findAll(low).mapNotNull { m ->
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: 0
        val ampm = m.groupValues[3]
        val before = low.substring(0, m.range.first).trimEnd()
        val introduced = listOf(" at", "alle", "all'", " ore").any { before.endsWith(it) } || before == "at" || before == "ore"
        if (m.groupValues[2].isEmpty() && ampm.isEmpty() && !introduced) return@mapNotNull null
        val hour = when (ampm) { "a" -> if (h == 12) 0 else h; "p" -> if (h == 12) 12 else h + 12; else -> h }
        if (hour !in 0..23 || min !in 0..59 || (ampm.isNotEmpty() && h !in 1..12)) null else LocalTime.of(hour, min)
    }.firstOrNull() ?: return null
    val days = listOf(
        DayOfWeek.MONDAY to listOf("monday", "mon", "lunedì", "lunedi"),
        DayOfWeek.TUESDAY to listOf("tuesday", "tues", "tue", "martedì", "martedi"),
        DayOfWeek.WEDNESDAY to listOf("wednesday", "wed", "mercoledì", "mercoledi"),
        DayOfWeek.THURSDAY to listOf("thursday", "thurs", "thur", "thu", "giovedì", "giovedi"),
        DayOfWeek.FRIDAY to listOf("friday", "fri", "venerdì", "venerdi"),
        DayOfWeek.SATURDAY to listOf("saturday", "sat", "sabato"),
        DayOfWeek.SUNDAY to listOf("sunday", "sun", "domenica"),
    )
    val today = now.atZone(zone).toLocalDate()
    val day = days.firstOrNull { (_, names) -> names.any { it in words } }?.first
    val candidate = when {
        "tomorrow" in words || "domani" in words -> today.plusDays(1).atTime(time).atZone(zone)
        day != null -> {
            val d = today.with(TemporalAdjusters.nextOrSame(day)).atTime(time).atZone(zone)
            if (d.toInstant().isAfter(now)) d else d.plusWeeks(1)
        }
        else -> {
            val d = today.atTime(time).atZone(zone)
            if (d.toInstant().isAfter(now)) d else d.plusDays(1)
        }
    }
    return candidate.toInstant()
}
