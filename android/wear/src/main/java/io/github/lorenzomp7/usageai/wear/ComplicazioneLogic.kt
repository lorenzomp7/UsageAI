package io.github.lorenzomp7.usageai.wear

/*
 * Mod. 30, sesta tornata (D32): logica pura della complicazione «UsageAI» sul quadrante (niente android.*, provata
 * con JUnit). Il dato è la riga più critica fra quelle che il telefono manda già al riquadro (prima riga del JSON
 * v1, in ordine «più critica prima»): nessun dato in più, nessuna credenziale.
 */

/**
 * Il contenuto della complicazione: [pct] come arriva (0…999), [testo] «82%», [titolo] il nome breve del servizio
 * («Claude»), [descrizione] per i lettori di schermo («Claude 5 h, 82%»).
 */
data class Complicazione(val pct: Int, val testo: String, val titolo: String, val descrizione: String) {
    /** Valore dell'anello (RANGED_VALUE da 0 a 100): oltre il 100% l'anello è pieno, il testo dice il valore vero. */
    val valoreAnello: Float get() = pct.coerceIn(0, 100).toFloat()
}

/** Titolo breve per il quadrante: la parte del nome prima dello spazio, al massimo 7 caratteri («ChatGPT/Codex» → «ChatGPT»). */
fun titoloComplicazione(nome: String): String {
    val t: String = nome.trim()
    val primo: String = t.substringBefore(' ').ifEmpty { t }
    return primo.take(7)
}

/** La riga più critica (la prima) da mostrare; null con l'invio spento sul telefono, senza dati o senza righe. */
fun datiComplicazione(dati: DatiTile?, spento: Boolean): Complicazione? {
    if (spento || dati == null) return null
    val r: RigaTile = dati.righe.firstOrNull() ?: return null
    val testo = "${r.pct}%"
    return Complicazione(pct = r.pct, testo = testo, titolo = titoloComplicazione(r.nome), descrizione = "${r.nome}, $testo")
}
