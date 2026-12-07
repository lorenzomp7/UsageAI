package io.github.lorenzomp7.usageai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.UnrecoverableKeyException

/**
 * Settima tornata, modifica 66 «Ritocchi dopo la sesta tornata» (punti 1–6, M1–M6 della revisione finale).
 * Funzioni pure provate con JUnit; dove l'aggancio sta in Activity, Worker o Keystore il test legge il sorgente (D37).
 */
class RitocchiSestaTest {
    private fun sorgente(relativo: String): String {
        val candidati = listOf("src/main/$relativo", "app/src/main/$relativo", "android/app/src/main/$relativo")
        val f = candidati.map { File(it) }.firstOrNull { it.isFile }
            ?: throw AssertionError("file non trovato: $relativo (provati: $candidati)")
        return f.readText(Charsets.UTF_8)
    }

    private fun kotlin(nome: String): String = sorgente("java/io/github/lorenzomp7/usageai/$nome")

    private fun conta(testo: String, cosa: String): Int = Regex(Regex.escape(cosa)).findAll(testo).count()

    // ---------- Punto 1 (M1): token di Codex e Grok rinnovato ma non salvato ----------

    @Test fun rinnovo_salvataggioCheFallisceSiRiprovaDopo2E10Secondi() = runBlocking {
        val pause = mutableListOf<Long>()
        var tentativi = 0
        var nonSalvati = 0
        val t = rinnovaSenzaAnnullare({ "nuovo" }, nonSalvato = { _, _ -> nonSalvati++ },
            aspetta = { pause += it }) { tentativi++; if (tentativi < 3) throw UnrecoverableKeyException("chiave") }
        assertEquals("nuovo", t)
        assertEquals(3, tentativi)
        assertEquals(listOf(2_000L, 10_000L), pause)
        assertEquals(listOf(2_000L, 10_000L), TOKEN_SAVE_RETRY_PAUSES_MS)
        assertEquals(0, nonSalvati)
    }

    @Test fun rinnovo_salvataggioSempreFallitoUsaIlTokenNuovo() = runBlocking {
        var tentativi = 0
        val nonSalvati = mutableListOf<Pair<String, Throwable>>()
        val t = rinnovaSenzaAnnullare({ "nuovo" }, nonSalvato = { tok, e -> nonSalvati += tok to e }, aspetta = {}) {
            tentativi++; throw UnrecoverableKeyException("chiave $tentativi")
        }
        // Prima l'eccezione risaliva e il token, già ruotato sul server, si perdeva.
        assertEquals("nuovo", t)
        assertEquals(3, tentativi)
        assertEquals(1, nonSalvati.size)
        assertEquals("nuovo", nonSalvati[0].first)
        assertTrue(nonSalvati[0].second is UnrecoverableKeyException)
        assertEquals("chiave 3", nonSalvati[0].second.message)   // l'ultimo errore
    }

    @Test fun rinnovo_salvataggioRiuscitoSubitoNessunaPausa() = runBlocking {
        val pause = mutableListOf<Long>()
        val salvati = mutableListOf<String>()
        val t = rinnovaSenzaAnnullare({ "nuovo" }, nonSalvato = { _, e -> throw e }, aspetta = { pause += it }) { salvati += it }
        assertEquals("nuovo", t)
        assertEquals(listOf("nuovo"), salvati)
        assertTrue(pause.isEmpty())
    }

    @Test fun rinnovo_annullatoDuranteLePauseSalvaLoStesso() = runBlocking {
        val primoFallito = CompletableDeferred<Unit>()
        var tentativi = 0
        var salvato: String? = null
        var nonSalvati = 0
        val job = launch {
            rinnovaSenzaAnnullare<String>({ "nuovo" }, nonSalvato = { _, _ -> nonSalvati++ }, pause = listOf(20L, 20L)) {
                tentativi++
                if (tentativi == 1) { primoFallito.complete(Unit); throw UnrecoverableKeyException("chiave") }
                salvato = it
            }
        }
        primoFallito.await()   // il job è nella prima pausa (delay vero)
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(2, tentativi)
        assertEquals("nuovo", salvato)
        assertEquals(0, nonSalvati)
    }

    @Test fun salvaConTentativi_laCancellazioneRisale() = runBlocking {
        val e = runCatching {
            salvaConTentativi(listOf(1L), {}) { throw kotlinx.coroutines.CancellationException("annullato") }
        }.exceptionOrNull()
        assertTrue(e is kotlinx.coroutines.CancellationException)
    }

    @Test fun tokenInSospeso_valeSoloConLaStessaCredenzialeSalvata() {
        val s = TokenInSospeso()
        s.registra("codex", "letta", "nuova")
        assertTrue(s.contiene("codex"))
        assertFalse(s.contiene("codex:@2"))   // ogni account per conto suo
        assertNull(s.daUsare("codex:@2", "letta"))
        assertEquals("nuova", s.daUsare("codex", "letta"))
        assertTrue(s.contiene("codex"))
        // La credenziale salvata è cambiata (nuovo «Codice», altro account): il token in sospeso non vale più.
        assertNull(s.daUsare("codex", "rifatta"))
        assertFalse(s.contiene("codex"))
        assertNull(s.daUsare("codex", "letta"))
        s.registra("grok", "a", "b")
        s.salvato("grok")
        assertFalse(s.contiene("grok"))
    }

    @Test fun tokenInSospeso_catenaDiRinnoviTieneLaCredenzialeDiPartenza() {
        val s = TokenInSospeso()
        s.registra("codex", "salvata", "n1")
        s.registra("codex", "n1", "n2")   // rinnovato di nuovo partendo dal token in sospeso
        assertEquals("n2", s.daUsare("codex", "salvata"))   // sul telefono c'è ancora la credenziale di partenza
        // Un rinnovo che non parte dal token in sospeso ricomincia dalla credenziale usata.
        s.registra("grok", "a", "b")
        s.registra("grok", "c", "d")
        assertNull(s.daUsare("grok", "a"))
        s.registra("grok", "c", "d")
        assertEquals("d", s.daUsare("grok", "c"))
    }

    @Test fun usaTokenInSospeso_salvaEDimenticaOppureTiene() {
        val s = TokenInSospeso()
        val salvati = mutableListOf<String>()
        // Niente in sospeso: la credenziale letta, senza salvare.
        assertEquals("letta", usaTokenInSospeso("codex", "letta", s) { salvati += it })
        assertTrue(salvati.isEmpty())
        // In sospeso e il salvataggio riesce: token nuovo, voce tolta.
        s.registra("codex", "letta", "nuova")
        assertEquals("nuova", usaTokenInSospeso("codex", "letta", s) { salvati += it })
        assertEquals(listOf("nuova"), salvati)
        assertFalse(s.contiene("codex"))
        // In sospeso e il salvataggio fallisce ancora: token nuovo lo stesso, una sola prova, voce tenuta.
        s.registra("grok", "letta", "nuova")
        var prove = 0
        assertEquals("nuova", usaTokenInSospeso("grok", "letta", s) { prove++; throw UnrecoverableKeyException("chiave") })
        assertEquals(1, prove)
        assertTrue(s.contiene("grok"))
        // Credenziale salvata cambiata nel frattempo: quella letta, senza salvare.
        prove = 0
        assertEquals("altra", usaTokenInSospeso("grok", "altra", s) { prove++ })
        assertEquals(0, prove)
        assertFalse(s.contiene("grok"))
    }

    @Test fun tokenNonSalvatoText_diceServizioKeystoreECodice() {
        val t = tokenNonSalvatoText("Codex")
        assertTrue(t, t.startsWith("Token di Codex rinnovato ma non salvato"))
        assertTrue(t, t.contains("Keystore"))
        assertTrue(t, t.contains("prossimo controllo"))
        assertTrue(t, t.contains("rifare «Codice»"))
    }

    @Test fun servizi_registranoIlTokenNonSalvato() {
        val s = kotlin("Services.kt")
        assertEquals(2, conta(s, "TokenNonSalvati.registra(store.scopedId(id), credential, t.toCredential())"))
        assertTrue(s.contains("private suspend fun fetchWithToken(http: Http, store: Store, saved: Parsers.OAuthToken, credential: String)"))
        assertTrue(s.contains("fetchWithToken(http, store, it, credential)"))
        assertTrue(kotlin("Store.kt").contains("fun scopedId(provider: String): String = scoped(provider)"))
    }

    @Test fun controllo_usaIlTokenInSospesoEDiceIlTesto() {
        val w = kotlin("UsageWorker.kt")
        assertTrue(w.contains("for ((service, letta) in active)"))
        assertTrue(w.contains("val credential = usaTokenInSospeso(service.id, letta, TokenNonSalvati) { store.updateCredential(service.id, it) }"))
        assertTrue(w.contains("if (TokenNonSalvati.contiene(service.id)) errors[service.id] = tokenNonSalvatoText(service.name) else errors.remove(service.id)"))
        // il token in sospeso si usa prima del try del servizio, nello stesso ciclo
        val ciclo = w.indexOf("for ((service, letta) in active)")
        assertTrue(w.indexOf("usaTokenInSospeso(") in ciclo..w.indexOf("val ws = service.fetch(http, store, credential)"))
    }
}
