package io.github.lorenzomp7.usageai

import android.content.Context
import java.io.File
import java.time.Instant

/**
 * Storico di 30 giorni sul telefono (mod. 21): `filesDir/storico.txt`, una riga per misura (StoricoLogic.kt, dove
 * ci sono anche la lettura e la scrittura del file).
 *
 * Il file è privato dell'app ed escluso dal backup e dal passaggio a un telefono nuovo (data_extraction_rules.xml).
 * Lettore e scrittore usano lo stesso oggetto @Synchronized; un errore dello storico non ferma mai il controllo (tutto dentro runCatching).
 */
object Storico {
    private const val FILE_NAME = "storico.txt"

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    /** Aggiunge le misure delle finestre lette in questo controllo (non le righe informative). */
    @Synchronized
    fun registra(context: Context, windows: List<UsageWindow>, now: Instant) {
        runCatching { registraStorico(file(context), windows, now) }
    }

    /** Tutte le misure salvate, in ordine di file (le righe rovinate si saltano). */
    @Synchronized
    fun punti(context: Context): List<Punto> = runCatching { leggiStorico(file(context)) }.getOrDefault(emptyList())

    /** Toglie le misure con [drop] vero sulla chiave (es. un account in più tolto, mod. 20 e 60). */
    @Synchronized
    fun togli(context: Context, drop: (String) -> Boolean) {
        runCatching { togliDalloStorico(file(context), drop) }
    }
}
