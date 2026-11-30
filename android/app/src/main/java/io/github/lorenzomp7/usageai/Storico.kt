package io.github.lorenzomp7.usageai

import android.content.Context
import java.io.File
import java.time.Instant

/**
 * Storico di 30 giorni sul telefono (mod. 21): `filesDir/storico.txt`, una riga per misura (StoricoLogic.kt).
 *
 * Il file è privato dell'app ed escluso dal backup (allowBackup="false"). Lettore e scrittore usano lo stesso
 * oggetto @Synchronized; un errore dello storico non ferma mai il controllo (tutto dentro runCatching).
 */
object Storico {
    private const val FILE_NAME = "storico.txt"

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    /** Aggiunge le misure delle finestre lette in questo controllo (non le righe informative). */
    @Synchronized
    fun registra(context: Context, windows: List<UsageWindow>, now: Instant) {
        runCatching {
            val f = file(context)
            val lines: List<String> = if (f.exists()) f.readLines(Charsets.UTF_8) else emptyList()
            val last = HashMap<String, Punto>()
            for (l in lines) parseStoricoLine(l)?.let { last[it.key] = it }
            val nuove = mutableListOf<String>()
            for (w in windows) {
                if (w.isInfo || !w.utilization.isFinite()) continue
                val line = storicoLine(Punto(now.epochSecond, w.key, w.utilization, w.resetsAt?.epochSecond))
                val p = parseStoricoLine(line) ?: continue   // così si confronta la misura come sarà riletta
                if (!shouldStore(last[p.key], p)) continue
                last[p.key] = p
                nuove += line
            }
            if (nuove.isNotEmpty()) f.appendText(nuove.joinToString("") { it + "\n" }, Charsets.UTF_8)
            // Si riscrive solo oltre 1 MB o quando la prima riga ha più di 31 giorni (un giorno di margine,
            // per non riscrivere il file a ogni controllo); chi legge guarda comunque solo 30 giorni.
            val first: Punto? = lines.firstOrNull()?.let { parseStoricoLine(it) }
            val old: Boolean = first != null && first.t < now.epochSecond - (STORICO_DAYS + 1) * 86_400L
            if (f.length() > STORICO_MAX_BYTES || old) {
                val kept = pruneStorico(lines + nuove, now)
                val tmp = File(f.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(kept.joinToString("") { it + "\n" }, Charsets.UTF_8)
                if (!tmp.renameTo(f)) {
                    f.writeText(kept.joinToString("") { it + "\n" }, Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    /** Tutte le misure salvate, in ordine di file (le righe rovinate si saltano). */
    @Synchronized
    fun punti(context: Context): List<Punto> = runCatching {
        val f = file(context)
        if (f.exists()) f.readLines(Charsets.UTF_8).mapNotNull { parseStoricoLine(it) } else emptyList()
    }.getOrDefault(emptyList())
}
