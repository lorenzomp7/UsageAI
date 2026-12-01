package io.github.lorenzomp7.usageai

import java.time.Instant

/*
 * Date in secondi Unix lette dalle risposte dei servizi: logica pura, senza Android. Su Windows lo stesso limite è
 * in windows/usageai/providers/base.py (MAX_EPOCH e from_epoch).
 *
 * Un numero enorme (1e20, 1e300) non è un'ora vera: senza controllo Instant.ofEpochSecond lancia DateTimeException
 * e Instant.ofEpochMilli satura ad anni assurdi. Oltre il 1/1/3000 la data si ignora, senza errori.
 */

const val EPOCH_MAX_SECONDS = 32_503_680_000L   // 1/1/3000, come base.MAX_EPOCH

/** Secondi Unix → Instant; null se null, non finito, ≤ 0 o oltre l'anno 3000 (mai eccezioni). */
fun safeEpochSeconds(seconds: Double?): Instant? {
    if (seconds == null || !seconds.isFinite() || seconds <= 0.0 || seconds > EPOCH_MAX_SECONDS) return null
    return Instant.ofEpochMilli((seconds * 1000).toLong())
}
