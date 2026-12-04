package io.github.lorenzomp7.usageai

import android.content.Context
import java.io.File
import java.time.Instant

/**
 * Registro diagnostico sul telefono (mod. 41): le ultime [DIAG_MAX_LINES] risposte dei servizi,
 * già mascherate da [diagLine] (niente password, cookie, token, email o nomi).
 *
 * Sta in filesDir (privato dell'app, escluso dal backup e dal passaggio a un telefono nuovo:
 * data_extraction_rules.xml) e si copia o si cancella dalla schermata principale. Un errore del registro non deve mai fermare un controllo:
 * tutto è dentro runCatching.
 */
object DiagLog {
    private const val FILE_NAME = "diag.log"

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    @Synchronized
    private fun read(context: Context): List<String> = runCatching {
        val f = file(context)
        if (f.exists()) f.readLines(Charsets.UTF_8).filter { it.isNotEmpty() } else emptyList()
    }.getOrDefault(emptyList())

    @Synchronized
    private fun add(context: Context, line: String) {
        runCatching {
            val lines = appendDiag(read(context), line)
            val f = file(context)
            val tmp = File(f.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(lines.joinToString("") { it + "\n" }, Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(lines.joinToString("") { it + "\n" }, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    /** Risposta HTTP (anche di errore): codice e primi caratteri del corpo mascherato. */
    fun http(context: Context, url: String, status: Int, body: String) {
        runCatching { add(context, diagLine(Instant.now(), url, status, body)) }
    }

    /** Errore di rete: [message] è solo il nome dell'eccezione, mai il suo testo. */
    fun network(context: Context, url: String, message: String) {
        runCatching { add(context, diagNetLine(Instant.now(), url, message)) }
    }

    /** Errore interno dell'app (es. una superficie di LiveSurfaces): [line] è già senza dati personali. */
    fun internal(context: Context, line: String) {
        runCatching { add(context, line) }
    }

    @Synchronized
    fun text(context: Context): String = read(context).joinToString("\n")

    @Synchronized
    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }

    @Synchronized
    fun count(context: Context): Int = read(context).size
}
