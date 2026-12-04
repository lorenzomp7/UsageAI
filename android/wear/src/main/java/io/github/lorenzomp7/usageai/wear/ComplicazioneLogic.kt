package io.github.lorenzomp7.usageai.wear

/*
 * Mod. 30, sesta tornata (D32): logica pura della complicazione «UsageAI» sul quadrante (niente android.*, provata
 * con JUnit). Il dato è la riga più critica fra quelle che il telefono manda già al riquadro (prima riga del JSON
 * v1, in ordine «più critica prima»): nessun dato in più, nessuna credenziale.
 */

import java.time.Duration
import java.time.Instant

/**
 * Il contenuto della complicazione: [pct] come arriva (0…999), [testo] «82%», [titolo] il nome breve del servizio
 * («Claude»), [descrizione] per i lettori di schermo («Claude 5 h, 82%»), [validaFino] fin quando il dato si mostra.
 */
data class Complicazione(
    val pct: Int, val testo: String, val titolo: String, val descrizione: String, val validaFino: Instant,
) {
    /** Valore dell'anello (RANGED_VALUE da 0 a 100): oltre il 100% l'anello è pieno, il testo dice il valore vero. */
    val valoreAnello: Float get() = pct.coerceIn(0, 100).toFloat()

    companion object {
        /**
         * Revisione B3, punto 2: per quanto il quadrante mostra il dato senza un invio nuovo dal telefono (che manda
         * dati a ogni controllo, di solito ogni 15-30 minuti). Dopo, la complicazione è vuota invece di mostrare per
         * giorni un valore vecchio; il riquadro invece resta e dice «dati di N h fa».
         */
        val VALIDITA: Duration = Duration.ofHours(3)

        /**
         * Revisione B3, punto 6: titolo breve fisso per ogni servizio del telefono (PROVIDER_NAMES nel modulo app),
         * al massimo 6 caratteri, perché il testo breve di una complicazione deve stare sotto i 7. Il nome intero
         * resta nella descrizione per i lettori di schermo. Un servizio nuovo va aggiunto qui (lo controlla il test).
         */
        val TITOLI: Map<String, String> = linkedMapOf(
            "Claude" to "Claude", "ChatGPT/Codex" to "GPT", "Gemini" to "Gemini", "Cursor" to "Cursor",
            "Copilot" to "Copilt", "OpenCode" to "OpCode", "Amp" to "Amp", "Windsurf" to "WSurf",
            "Perplexity" to "Pplx", "Grok" to "Grok", "Mistral" to "Mistrl", "OpenRouter" to "OpRout",
            "Kimi Code" to "Kimi", "z.ai" to "z.ai", "DeepSeek" to "DSeek", "Moonshot (API)" to "Moon",
            "xAI (API)" to "xAI", "DeepInfra" to "DInfra", "fal" to "fal",
        )
    }
}

/**
 * Titolo breve per il quadrante, al massimo 6 caratteri. Il telefono manda «<servizio> <finestra>» («ChatGPT/Codex
 * 5 h», «Claude Lavoro · 5 h»): per i servizi noti l'abbreviazione fissa di [Complicazione.TITOLI] («GPT»), con il
 * nome più lungo che combacia; per gli altri la prima parola, tagliata a 6.
 */
fun titoloComplicazione(nome: String): String {
    val t: String = nome.trim()
    val noto: String? = Complicazione.TITOLI.keys.filter { t == it || t.startsWith("$it ") }.maxByOrNull { it.length }
    if (noto != null) return Complicazione.TITOLI.getValue(noto)
    val primo: String = t.substringBefore(' ').ifEmpty { t }
    return primo.take(6)
}

/**
 * La riga più critica (la prima) da mostrare; null con l'invio spento sul telefono, senza dati o senza righe.
 * Valida per [Complicazione.VALIDITA] dall'invio, o fino al reset della riga se arriva prima (dopo il reset la
 * percentuale non vale più); un reset già passato all'invio non conta.
 */
fun datiComplicazione(dati: DatiTile?, spento: Boolean): Complicazione? {
    if (spento || dati == null) return null
    val r: RigaTile = dati.righe.firstOrNull() ?: return null
    val testo = "${r.pct}%"
    val limite: Instant = dati.aggiornato.plus(Complicazione.VALIDITA)
    val reset: Instant? = r.reset?.takeIf { it.isAfter(dati.aggiornato) }
    val validaFino: Instant = if (reset != null && reset.isBefore(limite)) reset else limite
    return Complicazione(
        pct = r.pct, testo = testo, titolo = titoloComplicazione(r.nome), descrizione = "${r.nome}, $testo",
        validaFino = validaFino,
    )
}
