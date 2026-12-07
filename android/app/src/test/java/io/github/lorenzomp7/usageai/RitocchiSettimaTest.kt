package io.github.lorenzomp7.usageai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.UnrecoverableKeyException

/**
 * Ottava tornata, modifica 67 «Ritocchi dopo la settima tornata» (note N8 e N9 della revisione della settima tornata).
 * Funzioni pure provate con JUnit; dove l'aggancio sta in Services, Worker o Keystore il test legge il sorgente (D37).
 */
class RitocchiSettimaTest {
    private fun sorgente(relativo: String): String {
        val candidati = listOf("src/main/$relativo", "app/src/main/$relativo", "android/app/src/main/$relativo")
        val f = candidati.map { File(it) }.firstOrNull { it.isFile }
            ?: throw AssertionError("file non trovato: $relativo (provati: $candidati)")
        return f.readText(Charsets.UTF_8)
    }

    private fun kotlin(nome: String): String = sorgente("java/io/github/lorenzomp7/usageai/$nome")

    private fun conta(testo: String, cosa: String): Int = Regex(Regex.escape(cosa)).findAll(testo).count()

    /** Dalla riga con [firma] alla graffa chiusa con lo stesso rientro. */
    private fun corpo(testo: String, firma: String): String {
        val righe = testo.lines()
        val i = righe.indexOfFirst { it.contains(firma) }
        if (i < 0) throw AssertionError("non trovato: $firma")
        val rientro = righe[i].takeWhile { it == ' ' }
        val fine = (i + 1 until righe.size).firstOrNull { righe[it] == "$rientro}" } ?: righe.lastIndex
        return righe.subList(i, fine + 1).joinToString("\n")
    }

    /**
     * Modello di Store: il testo cifrato in prefs («c(valore)», ogni setCredential lo cambia) e un Keystore rotto o no;
     * updateCredentialSe come quello vero, con aggiornaSeInvariata.
     */
    private class TelefonoFinto(var cifrata: String?, var rotto: Boolean) {
        val lock = Any()
        var tentativi = 0
        var cifrature = 0
        fun setCredential(v: String?) = synchronized(lock) { cifrata = v?.let { "c($it)" } }
        fun updateCredentialSe(v: String, attesa: String?): String? {
            tentativi++
            return aggiornaSeInvariata(lock, { cifrata }, attesa, {
                cifrature++
                if (rotto) throw UnrecoverableKeyException("chiave")
                "c($v)"
            }) { cifrata = it }
        }
    }

    private fun accessoCambiato(e: Throwable?) {
        assertTrue("$e", e is ApiException)
        assertEquals(ACCESSO_CAMBIATO_TEXT, e!!.message)
    }

    // ---------- Punto 1 (N8): token buttato perché l'accesso è cambiato → «Accesso cambiato» ----------

    @Test fun n8_codiceRifattoDuranteLePauseDaAccessoCambiato() = runBlocking {
        val tel = TelefonoFinto("c(L0)", rotto = true)
        val s = TokenInSospeso()
        val grezza = tel.cifrata
        val pause = mutableListOf<Long>()
        val e = runCatching {
            rinnovaESalvaSeInvariata("codex", "L0", s, { "N1" }, { it }, aspetta = {
                pause += it
                // nella pausa l'utente rifà «Codice» (setCredential rigenera la chiave e riesce)
                if (tel.cifrata == "c(L0)") { tel.setCredential("L1"); tel.rotto = false }
            }) { tel.updateCredentialSe(it, grezza) }
        }.exceptionOrNull()
        accessoCambiato(e)
        assertEquals("c(L1)", tel.cifrata)
        assertEquals(2, tel.tentativi)
        assertEquals(listOf(2_000L), pause)
        assertFalse(s.contiene("codex"))
    }

    @Test fun n8_accessoCambiatoPrimaDelRinnovoNessunaPausa() = runBlocking {
        val tel = TelefonoFinto("c(L0)", rotto = false)
        val s = TokenInSospeso()
        val grezza = tel.cifrata
        tel.setCredential("L1")   // fra la lettura del controllo e il rinnovo
        val pause = mutableListOf<Long>()
        val e = runCatching {
            rinnovaESalvaSeInvariata("codex", "L0", s, { "N1" }, { it }, aspetta = { pause += it }) { tel.updateCredentialSe(it, grezza) }
        }.exceptionOrNull()
        accessoCambiato(e)
        assertEquals("c(L1)", tel.cifrata)
        assertEquals(1, tel.tentativi)
        assertEquals(0, tel.cifrature)
        assertTrue(pause.isEmpty())
        assertFalse(s.contiene("codex"))
    }

    @Test fun n8_credenzialeToltaDaAccessoCambiato() = runBlocking {
        val tel = TelefonoFinto("c(L0)", rotto = false)
        val grezza = tel.cifrata
        tel.setCredential(null)   // «Cancella» o «Togli» durante il controllo
        val e = runCatching {
            rinnovaESalvaSeInvariata("grok", "L0", TokenInSospeso(), { "N1" }, { it }, aspetta = {}) { tel.updateCredentialSe(it, grezza) }
        }.exceptionOrNull()
        accessoCambiato(e)
        assertNull(tel.cifrata)   // non ricompare
    }

    @Test fun n8_rinnovoNormaleDaIlTokenNuovo() = runBlocking {
        val tel = TelefonoFinto("c(L0)", rotto = false)
        val s = TokenInSospeso()
        val pause = mutableListOf<Long>()
        val t = rinnovaESalvaSeInvariata("codex", "L0", s, { "N1" }, { it }, aspetta = { pause += it }) { tel.updateCredentialSe(it, "c(L0)") }
        assertEquals("N1", t)
        assertEquals("c(N1)", tel.cifrata)
        assertTrue(pause.isEmpty())
        assertFalse(s.contiene("codex"))
    }

    @Test fun n8_keystoreSempreRottoTieneIlTokenInSospeso() = runBlocking {
        val tel = TelefonoFinto("c(L0)", rotto = true)
        val s = TokenInSospeso()
        val pause = mutableListOf<Long>()
        val t = rinnovaESalvaSeInvariata("codex:@2", "L0", s, { "N1" }, { "t:$it" }, aspetta = { pause += it }) { tel.updateCredentialSe(it, "c(L0)") }
        assertEquals("N1", t)
        assertEquals(3, tel.tentativi)
        assertEquals(listOf(2_000L, 10_000L), pause)
        assertEquals("c(L0)", tel.cifrata)
        assertEquals("t:N1", s.daUsare("codex:@2", "L0"))   // D41: registrata con la credenziale usata
    }

    @Test fun n8_tokenInSospesoButtatoDaAccessoCambiato() {
        val tel = TelefonoFinto("c(L0)", rotto = false)
        val s = TokenInSospeso()
        s.registra("codex", "L0", "N1")
        var grezza = tel.cifrata
        tel.setCredential("L1")   // «Codice» rifatto dopo la lettura del controllo
        val e = runCatching {
            usaTokenInSospeso("codex", "L0", s) { v -> tel.updateCredentialSe(v, grezza)?.also { grezza = it } }
        }.exceptionOrNull()
        accessoCambiato(e)
        assertEquals("c(L1)", tel.cifrata)
        assertFalse(s.contiene("codex"))
    }

    @Test fun n8_tokenInSospesoSalvatoOTenuto() {
        val tel = TelefonoFinto("c(L0)", rotto = false)
        val s = TokenInSospeso()
        // Salvato: token nuovo e il testo cifrato atteso diventa quello scritto.
        s.registra("codex", "L0", "N1")
        var grezza = tel.cifrata
        assertEquals("N1", usaTokenInSospeso("codex", "L0", s) { v -> tel.updateCredentialSe(v, grezza)?.also { grezza = it } })
        assertEquals("c(N1)", grezza)
        assertFalse(s.contiene("codex"))
        // Keystore rotto: token nuovo lo stesso, voce tenuta.
        val rotto = TelefonoFinto("c(L0)", rotto = true)
        s.registra("grok", "L0", "N1")
        assertEquals("N1", usaTokenInSospeso("grok", "L0", s) { v -> rotto.updateCredentialSe(v, "c(L0)") })
        assertTrue(s.contiene("grok"))
        // Senza voce: la credenziale letta, senza salvare.
        var chiamate = 0
        assertEquals("L0", usaTokenInSospeso("claude", "L0", s) { chiamate++; "x" })
        assertEquals(0, chiamate)
    }

    @Test fun n8_testoAccessoCambiato() {
        assertTrue(ACCESSO_CAMBIATO_TEXT.contains("Accesso cambiato"))
        assertTrue(ACCESSO_CAMBIATO_TEXT.contains("prossimo controllo"))
        assertFalse(ACCESSO_CAMBIATO_TEXT.lowercase().contains("rifai"))   // l'accesso è appena stato rifatto
    }

    @Test fun n8_serviziUsanoRinnovaESalvaSeInvariata() {
        val sv = kotlin("Services.kt")
        assertEquals(2, conta(sv, "rinnovaESalvaSeInvariata(store.scopedId(id), credential, TokenNonSalvati,"))
        assertEquals(2, conta(sv, "{ it.toCredential() }) { store.updateCredentialSe(id, it, grezza) }"))
        assertEquals(0, conta(sv, "rinnovaSenzaAnnullare("))
        assertEquals(2, conta(sv, "val grezza = grezzaLetta(store.scopedId(id)) { store.credenzialeGrezza(id) }"))
        val f = corpo(kotlin("RinnovoLogic.kt"), "suspend fun <T> rinnovaESalvaSeInvariata(")
        val i = f.indexOf("rinnovaSenzaAnnullare(")
        assertTrue(i >= 0)
        assertTrue(f.indexOf("if (buttato) throw ApiException(ACCESSO_CAMBIATO_TEXT)") > i)
    }

    @Test fun n8_controlloUsaIlTokenInSospesoDentroIlTry() {
        val w = corpo(kotlin("UsageWorker.kt"), "private suspend fun checkLocked(context: Context)")
        val ciclo = w.indexOf("for ((service, letta) in active)")
        val prova = w.indexOf("try {", ciclo)
        val riga = w.indexOf("?.also { grezza = it } }", ciclo)
        assertTrue(ciclo >= 0 && prova > ciclo)
        assertTrue(riga in prova until w.indexOf("service.fetch(", ciclo))
        val ramo = w.substring(w.indexOf("catch (e: ApiException)", ciclo), w.indexOf("catch (e: Exception)", ciclo))
        assertFalse(ramo.contains("Notifier"))   // nessun avviso «rifai l'accesso»
    }

    // ---------- Punto 2 (N9): nessun commento cita il vecchio updateCredential ----------

    @Test fun n9_nessunCommentoCitaIlVecchioUpdateCredential() {
        val rel = "src/main/java/io/github/lorenzomp7/usageai"
        val cartella = listOf(rel, "app/$rel", "android/app/$rel").map { File(it) }.firstOrNull { it.isDirectory }
            ?: throw AssertionError("cartella non trovata: $rel")
        val vecchio = Regex("""\bupdateCredential\b""")   // non prende updateCredentialSe
        val trovati = cartella.listFiles { f -> f.name.endsWith(".kt") }!!.sortedBy { it.name }.flatMap { f ->
            f.readLines(Charsets.UTF_8).mapIndexedNotNull { i, riga -> if (vecchio.containsMatchIn(riga)) "${f.name}:${i + 1}: ${riga.trim()}" else null }
        }
        assertTrue(trovati.joinToString("\n"), trovati.isEmpty())
    }
}
