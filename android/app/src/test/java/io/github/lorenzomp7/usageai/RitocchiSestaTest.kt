package io.github.lorenzomp7.usageai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    /** Dalla riga con [firma] alla graffa chiusa con lo stesso rientro. */
    private fun corpo(testo: String, firma: String): String {
        val righe = testo.lines()
        val i = righe.indexOfFirst { it.contains(firma) }
        if (i < 0) throw AssertionError("non trovato: $firma")
        val rientro = righe[i].takeWhile { it == ' ' }
        val fine = (i + 1 until righe.size).firstOrNull { righe[it] == "$rientro}" } ?: righe.lastIndex
        return righe.subList(i, fine + 1).joinToString("\n")
    }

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

    // Mod. 67 (N11, D55): attese con un limite, una regressione dà un rosso invece di bloccare la CI.
    @Test(timeout = 10_000) fun rinnovo_annullatoDuranteLePauseSalvaLoStesso() = runBlocking {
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
        withTimeout(5_000) { primoFallito.await() }   // il job è nella prima pausa (delay vero)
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
        assertEquals("letta", usaTokenInSospeso("codex", "letta", s) { salvati += it; "c($it)" })
        assertTrue(salvati.isEmpty())
        // In sospeso e il salvataggio riesce: token nuovo, voce tolta.
        s.registra("codex", "letta", "nuova")
        assertEquals("nuova", usaTokenInSospeso("codex", "letta", s) { salvati += it; "c($it)" })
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
        assertEquals("altra", usaTokenInSospeso("grok", "altra", s) { prove++; "c" })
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
        // mod. 67 (N8): la registrazione sta in rinnovaESalvaSeInvariata, usata da Codex e Grok
        assertEquals(1, conta(kotlin("RinnovoLogic.kt"), "sospesi.registra(sid, usata, testo(tok))"))
        assertEquals(2, conta(s, "rinnovaESalvaSeInvariata(store.scopedId(id), credential, TokenNonSalvati,"))
        assertTrue(s.contains("private suspend fun fetchWithToken(http: Http, store: Store, saved: Parsers.OAuthToken, credential: String)"))
        assertTrue(s.contains("fetchWithToken(http, store, it, credential)"))
        assertTrue(kotlin("Store.kt").contains("fun scopedId(provider: String): String = scoped(provider)"))
    }

    @Test fun controllo_usaIlTokenInSospesoEDiceIlTesto() {
        val w = kotlin("UsageWorker.kt")
        assertTrue(w.contains("for ((service, letta) in active)"))
        assertTrue(w.contains("val credential = usaTokenInSospeso(service.id, letta, TokenNonSalvati) { v -> store.updateCredentialSe(service.id, v, grezza)?.also { grezza = it } }"))
        assertTrue(w.contains("if (TokenNonSalvati.contiene(service.id)) errors[service.id] = tokenNonSalvatoText(service.name) else errors.remove(service.id)"))
        // il token in sospeso si usa prima della fetch del servizio, nello stesso ciclo (dentro il try: mod. 67)
        val ciclo = w.indexOf("for ((service, letta) in active)")
        assertTrue(w.indexOf("usaTokenInSospeso(") in ciclo..w.indexOf("service.fetch(http, store, credential)"))
    }

    // ---------- Punto 2 (M2): credenziali salvate e lette fuori dal thread principale ----------

    private fun ioFinto() = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "io-finto") }

    @Test(timeout = 10_000) fun salvaCredenzialeSuIo_salvaSullIoEAvvisaSulChiamante() {
        val ex = ioFinto()
        try {
            val io = ex.asCoroutineDispatcher()
            // Confronto fra thread, non fra nomi: con Gradle (-ea) kotlinx.coroutines aggiunge « @coroutine#N » al nome.
            val threadIo: Thread = ex.submit<Thread> { Thread.currentThread() }.get(5, java.util.concurrent.TimeUnit.SECONDS)
            runBlocking {
                val chiamante = Thread.currentThread()
                var doveSalva: Thread? = null
                assertTrue(salvaCredenzialeSuIo({ doveSalva = Thread.currentThread() }, io) { throw AssertionError("nessun errore") })
                assertSame(threadIo, doveSalva)
                var doveErrore: Thread? = null
                val ok = salvaCredenzialeSuIo({ throw UnrecoverableKeyException("chiave") }, io) {
                    assertTrue(it is UnrecoverableKeyException)
                    doveErrore = Thread.currentThread()
                }
                assertFalse(ok)
                assertSame(chiamante, doveErrore)   // il Toast parte sul thread della schermata
            }
        } finally {
            ex.shutdownNow()
        }
    }

    @Test(timeout = 10_000) fun salvaCredenzialeSuIo_finisceAncheSeLaSchermataSiChiude() {
        val ex = ioFinto()
        try {
            val io = ex.asCoroutineDispatcher()
            runBlocking {
                val partito = java.util.concurrent.CountDownLatch(1)
                val via = java.util.concurrent.CountDownLatch(1)
                var salvato = false
                var errori = 0
                var dopo = false
                var arrivato = false
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    if (salvaCredenzialeSuIo({
                            partito.countDown()
                            arrivato = via.await(5, java.util.concurrent.TimeUnit.SECONDS)
                            salvato = true
                        }, io) { errori++ }) dopo = true
                }
                // UNDISPATCHED: il salvataggio è già partito prima che la schermata possa chiudersi
                assertTrue(partito.await(5, java.util.concurrent.TimeUnit.SECONDS))
                job.cancel()   // onDestroy: scope.cancel()
                via.countDown()
                job.join()
                // sul thread della schermata il via non arriva mai (lo dà lo stesso thread): rosso in 5 s, non un blocco
                assertTrue("il salvataggio deve girare fuori dal thread della schermata", arrivato)
                assertTrue(salvato)
                assertEquals(0, errori)
                assertFalse(dopo)   // Toast, refresh() e finish() solo se la schermata c'è ancora
            }
        } finally {
            ex.shutdownNow()
        }
    }

    @Test fun credenziali_maiCifrateSulThreadPrincipale() {
        for (nome in listOf("MainActivity.kt", "LoginActivity.kt")) {
            val src = kotlin(nome)
            val conValore = src.lines().filter { it.contains("setCredential(") && !Regex("""setCredential\(.*, null\)""").containsMatchIn(it) }
            assertTrue(nome, conValore.isNotEmpty())
            for (riga in conValore) assertTrue("$nome: $riga", riga.contains("salvaCredenzialeSuIo({") && riga.contains("{ credenzialeNonSalvata() }"))
            assertFalse(nome, src.contains("salvaCredenziale({"))
            assertTrue(nome, src.contains("Toast.makeText(this, CREDENTIAL_SAVE_FAILED_TEXT, Toast.LENGTH_LONG).show()"))
        }
        val main = kotlin("MainActivity.kt")
        assertTrue(corpo(main, "private fun askCredential(").contains("scope.launch(start = CoroutineStart.UNDISPATCHED) {"))
        val login = kotlin("LoginActivity.kt")
        assertTrue(login.contains("private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)"))
        assertEquals(2, conta(login, "scope.launch(start = CoroutineStart.UNDISPATCHED) {"))
        assertFalse(login.contains("Store(this).credential("))
        assertTrue(login.contains("withContext(Dispatchers.IO) { Store(applicationContext).credential(service.id) }"))
        val distruggi = corpo(login, "override fun onDestroy()")
        assertTrue(distruggi.contains("scope.cancel()"))
        assertTrue(distruggi.indexOf("scope.cancel()") < distruggi.indexOf("super.onDestroy()"))
        // la lettura in corso di Windsurf resta «una alla volta» fino alla fine della decifratura
        assertTrue(corpo(login, "private fun readWindsurfBundle(").contains("} finally {\n                    windsurfPending = false"))
    }

    @Test fun crypto_lockEquoConLaPausaDentro() {
        val crypto = corpo(kotlin("Store.kt"), "private object Crypto")
        assertTrue(crypto.contains("private val lock = java.util.concurrent.locks.ReentrantLock(true)"))
        assertEquals(2, conta(crypto, "lock.withLock {"))
        assertFalse(crypto.contains("synchronized("))
        // D44: pausa e rigenerazione restano dentro il lock (sennò torna la race N3)
        val cifra = corpo(crypto, "fun encrypt(plain: String, allowRegenerate: Boolean): String = lock.withLock {")
        assertTrue(cifra.contains("Thread.sleep(KEY_RETRY_PAUSE_MS)"))
        assertTrue(cifra.contains("deleteEntry(ALIAS)"))
        assertTrue(corpo(crypto, "fun decrypt(encoded: String): String = lock.withLock {").contains("key()"))
    }

    // ---------- Punto 3 (M3): Windsurf riprova da solo dopo un salvataggio fallito ----------

    @Test fun windsurf_nuovoTentativoDopoErroreAlPiuTre() {
        assertEquals(3, WINDSURF_SAVE_RETRY_MAX)
        assertFalse(windsurfNuovoTentativoDopoErrore(0))
        for (n in 1..3) assertTrue("$n", windsurfNuovoTentativoDopoErrore(n))
        assertFalse(windsurfNuovoTentativoDopoErrore(4))
        assertFalse(windsurfNuovoTentativoDopoErrore(-1))
    }

    @Test fun windsurf_salvataggioFallitoRiprovaFra3Secondi() {
        val login = kotlin("LoginActivity.kt")
        assertTrue(login.contains("private var windsurfSalvataggiFalliti = 0"))
        val i = login.indexOf("setCredential(service.id, compact)")
        assertTrue(i >= 0)
        val tratto = login.substring(i, login.indexOf("return@launch", i))
        assertTrue(tratto.contains("done = false   // revisione N5: l'app resta aperta; rev. 7 (M3): nuovo tentativo fra 3 s"))
        assertTrue(tratto.contains("if (windsurfNuovoTentativoDopoErrore(++windsurfSalvataggiFalliti)) {"))
        assertTrue(tratto.contains("web.removeCallbacks(windsurfRetry)"))
        assertTrue(tratto.contains("web.postDelayed(windsurfRetry, 3_000)"))
        assertEquals(2, conta(login, "postDelayed(windsurfRetry, 3_000)"))
        // «Accedi» con i cookie resta com'è (D45)
        val sessione = corpo(login, "private fun checkForSession(")
        assertFalse(sessione.contains("postDelayed("))
        assertTrue(sessione.contains("done = false   // revisione N5: l'app resta aperta; si riprova al prossimo caricamento della pagina"))
    }

    // ---------- Punto 4 (M4, D46): Copilot, credenziale cambiata = account nuovo anche su Android ----------

    @Test fun copilot_credenzialeCambiataAvvisaDiNuovo() {
        assertEquals(setOf("copilot", "copilot:@2"),
            copilotCredenzialiCambiate(setOf("claude", "copilot", "codex:@3", "copilot:@2", "copilotx")))
        assertTrue(copilotCredenzialiCambiate(emptySet()).isEmpty())
        // Già avvisato questo mese; la credenziale reincollata (anche uguale) lo toglie dai già avvisati: un avviso in più.
        val oltre = listOf(UsageWindow("copilot", "copilot:overage", "Uso aggiuntivo in corso", 100.0, null, null,
            note = "Crediti oltre i compresi"))
        val notificati = setOf("copilot", "copilot:@2") - copilotCredenzialiCambiate(setOf("copilot"))
        val (avvisi, dopo) = copilotOverageAlerts(oltre, notificati, setOf("copilot", "copilot:@2"))
        assertEquals(listOf("copilot:overage"), avvisi.map { it.key })
        assertEquals(setOf("copilot", "copilot:@2"), dopo)
        assertTrue(copilotOverageAlerts(oltre, dopo, setOf("copilot", "copilot:@2")).first.isEmpty())   // poi una sola
    }

    @Test fun controllo_togliCopilotCambiatiDentroIlMutex() {
        val w = kotlin("UsageWorker.kt")
        val controllo = corpo(w, "private suspend fun checkLocked(context: Context)")
        val riga = "copilotCredenzialiCambiate(changed).takeIf { it.isNotEmpty() }?.let { " +
            "SaldiPrefs.setCopilotNotified(context, SaldiPrefs.copilotNotified(context) - it) }"
        assertTrue(controllo.contains(riga))
        val i = controllo.indexOf(riga)
        assertTrue(controllo.indexOf("val changed = store.credentialChanged") in 0 until i)
        assertTrue(i < controllo.indexOf("SaldiAvvisi.check("))
        // checkLocked gira solo dentro il mutex del controllo
        assertTrue(w.contains("mutex.withLock { checkLocked("))
    }

    // ---------- Punto 5 (M5, D47): credentialPlan senza valori predefiniti per serie, istante e ora ----------

    @Test fun credentialPlan_nessunPredefinitoPerSerieIstanteEOra() {
        val c = kotlin("ControlloLogic.kt")
        val inizio = c.indexOf("fun credentialPlan(")
        val firma = c.substring(inizio, c.indexOf("): CredentialPlan {", inizio))
        // Senza nowMs il limite di tempo non scattava mai (nowMs = 0L): ora chi chiama deve passare tutto lo stato.
        for (p in listOf("failStreak: Map<String, Int>", "failSince: Map<String, Long>", "nowMs: Long")) {
            assertTrue(p, firma.contains(p))
            assertFalse(p, Regex(Regex.escape(p) + """\s*=""").containsMatchIn(firma))
        }
        assertTrue(firma.contains("limit: Int = CREDENTIAL_FAIL_LIMIT"))
        assertTrue(firma.contains("minMs: Long = CREDENTIAL_FAIL_MIN_MS"))
        assertTrue(c.contains("tutti gli argomenti di stato sono obbligatori"))
    }

    // ---------- Punto 6 (M6, D48): windsurfSamePage e URI senza host ----------

    @Test fun windsurfSamePage_uriSenzaHostMaiLaStessa() {
        for (u in listOf("about:blank", "data:text/html,ciao", "file:///sdcard/a.html", "/solo/percorso", "https:///senza-host")) {
            assertFalse(u, windsurfSamePage(u, u))   // neanche di sé stesso
            assertFalse(u, windsurfSamePage(u, "https://windsurf.com/"))
            assertFalse(u, windsurfSamePage("https://windsurf.com/", u))
        }
        assertFalse(windsurfSamePage("about:blank", "about:srcdoc"))
        assertFalse(windsurfSamePage("about:blank", null))
        // Restano come prima: null con null, ripiego per stringa, stessa pagina con query e frammento diversi.
        assertTrue(windsurfSamePage(null, null))
        assertTrue(windsurfSamePage("non un url ^", "non un url ^?x"))
        assertTrue(windsurfSamePage("https://windsurf.com/a?t=1#x", "http://WINDSURF.com./a/?t=2"))
        assertFalse(windsurfSamePage("https://windsurf.com/a", "https://windsurf.com/b"))
    }

    @Test fun windsurfSameSessionStep_aboutBlankNonAccumula() {
        // Una pagina vuota fra un redirect e l'altro azzera il contatore della stessa pagina invece di farlo crescere.
        assertEquals(WindsurfSameStep(1, 3, false), windsurfSameSessionStep(2, 2, "about:blank", "about:blank", true, false))
        assertEquals(WindsurfSameStep(3, 3, true), windsurfSameSessionStep(2, 2, "https://windsurf.com/a", "https://windsurf.com/a", true, false))
    }

    // ---------- Revisione della settima tornata, P1 e P2 ----------

    /** Modello di Store per P1: prefs con il testo cifrato («c(valore)», ogni setCredential lo cambia) e un Keystore rotto o no. */
    private class PrefsFinte(var cifrata: String?, var rotto: Boolean) {
        val lock = Any()
        var tentativi = 0
        fun setCredential(v: String) = synchronized(lock) { cifrata = "c($v)" }
        /** Come Store.updateCredentialSe: testo cifrato scritto, null se la credenziale salvata non è più [attesa]. */
        fun updateCredentialSe(v: String, attesa: String?): String? {
            tentativi++
            return aggiornaSeInvariata(lock, { cifrata }, attesa, { if (rotto) throw UnrecoverableKeyException("chiave"); "c($v)" }) { cifrata = it }
        }
    }

    @Test fun rev7P1_codiceRifattoDuranteLePauseResta() = runBlocking {
        val tel = PrefsFinte("c(L0)", rotto = true)
        val s = TokenInSospeso()
        val grezza = tel.cifrata   // letta prima delle credenziali del controllo
        var nonSalvati = 0
        val t = rinnovaSenzaAnnullare({ "N1" }, nonSalvato = { tok, _ -> nonSalvati++; s.registra("codex", "L0", tok) }, aspetta = {
            // nella pausa l'utente rifà «Codice» (setCredential rigenera la chiave e riesce): sul telefono c'è L1
            if (tel.cifrata == "c(L0)") { tel.setCredential("L1"); tel.rotto = false }
        }) { tel.updateCredentialSe(it, grezza) }
        assertEquals("N1", t)   // rinnovaSenzaAnnullare lo dà; il servizio lo butta con rinnovaESalvaSeInvariata, mod. 67
        assertEquals("c(L1)", tel.cifrata)   // il nuovo accesso resta
        assertEquals(2, tel.tentativi)   // dopo la pausa non si ritenta più: il token vecchio si butta
        assertEquals(0, nonSalvati)
        assertFalse(s.contiene("codex"))
    }

    @Test fun rev7P1_aggiornaSeInvariata() {
        var v: String? = "a"
        val lock = Any()
        var cifrature = 0
        assertEquals("b", aggiornaSeInvariata(lock, { v }, "a", { cifrature++; "b" }) { v = it })
        assertEquals("b", v)
        assertNull(aggiornaSeInvariata(lock, { v }, "a", { cifrature++; "c" }) { v = it })
        assertEquals("b", v)
        assertEquals(1, cifrature)   // cambiata: niente cifratura (né errori del Keystore)
        // Cambiata mentre si cifrava (setCredential in parallelo): non si scrive.
        assertNull(aggiornaSeInvariata(lock, { v }, "b", { v = "nuovo accesso"; "x" }) { v = it })
        assertEquals("nuovo accesso", v)
        v = null   // credenziale tolta («Togli» un account): non ricompare
        assertNull(aggiornaSeInvariata(lock, { v }, null, { "d" }) { v = it })
        assertNull(v)
    }

    @Test fun rev7P1_tokenInSospesoNonSovrascriveUnNuovoAccesso() {
        val tel = PrefsFinte("c(L0)", rotto = false)
        val s = TokenInSospeso()
        s.registra("codex", "L0", "N1")
        val grezza = tel.cifrata
        tel.setCredential("L1")   // «Codice» rifatto dopo la lettura del controllo
        var attesa = grezza
        // mod. 67 (N8): token in sospeso buttato → «Accesso cambiato» invece dei dati dell'account vecchio
        val e = runCatching { usaTokenInSospeso("codex", "L0", s) { v -> tel.updateCredentialSe(v, attesa)?.also { attesa = it } } }.exceptionOrNull()
        assertTrue("$e", e is ApiException && e.message == ACCESSO_CAMBIATO_TEXT)
        assertEquals("c(L1)", tel.cifrata)
        assertFalse(s.contiene("codex"))   // token in sospeso tolto
        // Salvato davvero: il testo cifrato atteso per il rinnovo dello stesso controllo diventa quello nuovo.
        val tel2 = PrefsFinte("c(L0)", rotto = false)
        s.registra("codex", "L0", "N1")
        var attesa2 = tel2.cifrata
        usaTokenInSospeso("codex", "L0", s) { v -> tel2.updateCredentialSe(v, attesa2)?.also { attesa2 = it } }
        assertEquals("c(N1)", attesa2)
        assertNotNull(tel2.updateCredentialSe("N2", attesa2))
        assertEquals("c(N2)", tel2.cifrata)
    }

    @Test fun rev7P1_grezzaLettaDalControllo() = runBlocking {
        assertEquals("riletta", grezzaLetta("codex") { "riletta" })   // fuori dal controllo: si rilegge
        withContext(CredenzialeLetta("codex:@2", "c(L0)")) {
            assertEquals("c(L0)", grezzaLetta("codex:@2") { "riletta" })
            assertEquals("riletta", grezzaLetta("codex") { "riletta" })   // un altro servizio: non vale
        }
    }

    @Test fun rev7P2_rinnovoSalvatoTogliIlTestoDelTokenNonSalvato() = runBlocking {
        val s = TokenInSospeso()
        s.registra("codex", "L0", "N1")
        // La riprova di N1 fallisce (una volta), poi N1 si rinnova in N2 e N2 si salva.
        val cred = usaTokenInSospeso("codex", "L0", s) { throw UnrecoverableKeyException("chiave") }
        assertEquals("N1", cred)
        assertTrue(s.contiene("codex"))
        val salvati = mutableListOf<String>()
        val t = rinnovaSenzaAnnullare({ "N2" }, nonSalvato = { tok, _ -> s.registra("codex", cred, tok) }, aspetta = {}) {
            salvaRinnovato("codex", s) { salvati += it }
        }
        assertEquals("N2", t)
        assertEquals(listOf("N2"), salvati)
        assertFalse(s.contiene("codex"))   // niente più «rinnovato ma non salvato»
        // Un salvataggio che fallisce non toglie la voce (si ritenta e poi si registra).
        s.registra("grok", "L0", "N1")
        runCatching { salvaRinnovato("grok", s) { throw UnrecoverableKeyException("chiave") } }
        assertTrue(s.contiene("grok"))
    }

    @Test fun rev7P1P2_sorgenti() {
        val sv = kotlin("Services.kt")
        assertEquals(1, conta(kotlin("RinnovoLogic.kt"), "salvaRinnovato(sid, sospesi) { buttato = scriviSe(testo(it)) == null }"))   // mod. 67
        assertEquals(2, conta(sv, "{ store.updateCredentialSe(id, it, grezza) }"))
        assertEquals(2, conta(sv, "val grezza = grezzaLetta(store.scopedId(id)) { store.credenzialeGrezza(id) }"))
        assertFalse(sv.contains("store.updateCredential("))
        val st = kotlin("Store.kt")
        assertFalse(st.contains("fun updateCredential("))
        val se = corpo(st, "fun updateCredentialSe(provider: String, value: String, attesa: String?): String?")
        assertTrue(se.contains("aggiornaSeInvariata(CRED_LOCK, { prefs.getString(key, null) }, attesa, { Crypto.encrypt(value.trim(), allowRegenerate = false) })"))
        assertTrue(corpo(st, "fun setCredential(provider: String").contains("synchronized(CRED_LOCK) { e.apply() }"))
        assertFalse(st.contains("gira sul thread principale"))   // KDoc del lock di Crypto aggiornata (rev. 7)
        val w = corpo(kotlin("UsageWorker.kt"), "private suspend fun checkLocked(context: Context)")
        val grezze = w.indexOf("val grezze = all.associate { it.id to store.credenzialeGrezza(it.id) }")
        assertTrue(grezze in 0 until w.indexOf("val plan = credentialPlan("))   // prima delle letture
        assertTrue(w.contains("{ v -> store.updateCredentialSe(service.id, v, grezza)?.also { grezza = it } }"))
        assertTrue(w.contains("withContext(CredenzialeLetta(service.id, grezza)) { service.fetch(http, store, credential) }"))
    }
}
