package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/*
 * Dato fermo (mod. 7): quando un servizio è in errore la sua riga mostra ancora l'ultimo dato letto, e qui si
 * dice da quanto è fermo. Logica pura, senza Android; è la stessa di windows/usageai/dato_fermo.py.
 */

/**
 * «dato di 45 min fa» sotto un'ora, «dato di 2 h fa» sotto 48 ore (ore per difetto), oltre «dato del 28/11 14:05».
 * Null se [fetchedAt] manca o se il dato ha meno di [minAgeMs] millisecondi (non è ancora fermo).
 */
fun staleDataText(fetchedAt: Instant?, now: Instant, minAgeMs: Long, zone: ZoneId = ZoneId.systemDefault()): String? {
    val at: Instant = fetchedAt ?: return null
    val ageMs: Long = Duration.between(at, now).toMillis()
    if (ageMs < minAgeMs || ageMs < 0L) return null
    val minutes: Long = ageMs / 60_000L
    return when {
        minutes < 60L -> "dato di $minutes min fa"
        minutes < 48L * 60L -> "dato di ${minutes / 60L} h fa"
        else -> {
            val t = at.atZone(zone)
            "dato del %02d/%02d %02d:%02d".format(t.dayOfMonth, t.monthValue, t.hour, t.minute)
        }
    }
}

/**
 * Vero se la finestra è di un servizio in errore: per gli account in più (chiave «claude:@2:…») conta l'errore
 * di quell'account («claude:@2»), per gli altri quello del servizio ([UsageWindow.provider]).
 */
fun windowHasError(w: UsageWindow, errorKeys: Collection<String>): Boolean {
    // Account in più (B3): la chiave «claude:@2:five_hour» appartiene all'account «claude:@2».
    val parts: List<String> = w.key.split(':')
    val tag: String = parts.getOrNull(1) ?: ""
    val account: String? = if (parts.size >= 3 && tag.length > 1 && tag[0] == '@' && tag.drop(1).all { it.isDigit() })
        "${parts[0]}:$tag" else null
    return if (account != null) account in errorKeys else w.provider in errorKeys
}
