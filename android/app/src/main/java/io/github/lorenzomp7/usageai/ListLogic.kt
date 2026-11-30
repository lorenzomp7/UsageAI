package io.github.lorenzomp7.usageai

import java.time.Instant
import java.time.ZoneId

/**
 * Logica pura del widget «UsageAI · elenco» (mod. 24): righe, testi e scelta del layout compatto.
 * Niente Android: si prova con JUnit. L'ordine «dalla più critica» arriva solo da Critical.kt.
 */

/** Righe dell'elenco: tutte le finestre con percentuale di tutti i servizi, dalla più critica. */
fun listRows(windows: List<UsageWindow>, now: Instant): List<UsageWindow> = criticalFirst(windows.filter { !it.isInfo }, now)

/**
 * Riga sotto la barra: il motivo, se la finestra è critica, e il reset, es. «esaurita · reset ven 09:00 (tra 1 g 21 h)».
 * Senza reset «nessun reset» (formatReset direbbe «nessuna finestra attiva», che qui confonde).
 */
fun listRowSub(w: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
    (criticalReason(w, now)?.let { "$it · " } ?: "") + (w.resetsAt?.let { formatReset(it, now, zone) } ?: "nessun reset")

/**
 * Vero se il widget è alto meno di 115 dp: si mostra solo la riga più critica. Sotto quella misura, con
 * l'intestazione di 48 dp (pulsante aggiorna), dell'elenco si vedrebbe solo una riga tagliata.
 * 0 (misura mancante) = elenco.
 */
fun listCompact(heightDp: Int): Boolean = heightDp in 1 until 115   // stessa soglia in ListWidget (SizeF)

/** Intestazione: «Aggiornato alle 14:05», «Aggiornato alle 14:05 · 2 con errori» oppure «Mai aggiornato». */
fun listHeader(lastCheck: Long, errorCount: Int, zone: ZoneId = ZoneId.systemDefault()): String {
    if (lastCheck <= 0L) return "Mai aggiornato"
    val t = Instant.ofEpochMilli(lastCheck).atZone(zone)
    val base = "Aggiornato alle %02d:%02d".format(t.hour, t.minute)
    return if (errorCount > 0) "$base · $errorCount con errori" else base
}
