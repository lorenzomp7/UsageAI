package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Revisione sesta, Android core (B2). Dove l'aggancio non si può eseguire sulla JVM (WorkManager, Activity, manifest e
 * risorse) il test legge il sorgente: i percorsi si provano in ordine perché Gradle parte da `android/app` e
 * gli script locali anche da altre cartelle.
 */
class RevisioneSestaAndroidTest {
    private fun sorgente(relativo: String): String {
        val candidati = listOf("src/main/$relativo", "app/src/main/$relativo", "android/app/src/main/$relativo")
        val f = candidati.map { File(it) }.firstOrNull { it.isFile }
            ?: throw AssertionError("file non trovato: $relativo (provati: $candidati)")
        return f.readText(Charsets.UTF_8)
    }

    private fun kotlin(nome: String): String = sorgente("java/io/github/lorenzomp7/usageai/$nome")

    // ---------- A1: backup, passaggio a un telefono nuovo e credenziale non leggibile ----------

    @Test fun credentialPlanSeparaLeggibiliNonLeggibiliPasseggereEAssenti() {
        val letture = mapOf(
            "claude" to CredentialRead.Readable("sk-1"), "codex" to CredentialRead.Unreadable,
            "cursor" to CredentialRead.Missing, "claude:@2" to CredentialRead.Readable("sk-2"),
            "gemini" to CredentialRead.Failed("KeyStoreException"),
        )
        val p = credentialPlan(listOf("claude", "codex", "cursor", "claude:@2", "gemini"), { letture.getValue(it) }, emptyMap(), emptyMap(), 0L)
        assertEquals(listOf("claude" to "sk-1", "claude:@2" to "sk-2"), p.readable)
        assertEquals(listOf("codex"), p.unreadable)   // salvata ma non decifrabile: non si salta in silenzio
        assertEquals(listOf("gemini" to "KeyStoreException"), p.failed)   // errore passeggero del Keystore
        // «cursor» non ha niente di salvato: né leggibile né da segnalare
        assertFalse("cursor" in p.unreadable || p.readable.any { it.first == "cursor" } || p.failed.any { it.first == "cursor" })
    }

    /** Stesso nome semplice della classe di Android (il file della logica è puro: si riconosce per nome). */
    private class KeyPermanentlyInvalidatedException : java.security.InvalidKeyException("chiave invalidata")

    @Test fun classificazioneDegliErroriDiDecifratura() {
        // Permanenti subito: chiave diversa, dato rovinato o non valido, configurazione del dispositivo, chiave invalidata.
        for (e in listOf(javax.crypto.AEADBadTagException("tag"), javax.crypto.BadPaddingException("padding"),
                IllegalArgumentException("bad base-64"), java.security.NoSuchAlgorithmException("AES/GCM"),
                javax.crypto.NoSuchPaddingException("NoPadding"), java.security.InvalidAlgorithmParameterException("iv"),
                KeyPermanentlyInvalidatedException())) {
            assertTrue(e.javaClass.simpleName, isPermanentDecryptError(e))
        }
        // Passeggere (fino al limite di controlli di fila): il Keystore le lancia anche per errori temporanei.
        for (e in listOf(javax.crypto.IllegalBlockSizeException("ambigua"), java.security.UnrecoverableKeyException("load"),
                java.security.InvalidKeyException("Keystore operation failed"), java.security.KeyStoreException("occupato"),
                java.security.ProviderException("keystore2"), IllegalStateException("x"), java.io.IOException("x"))) {
            assertFalse(e.javaClass.simpleName, isPermanentDecryptError(e))
        }
    }

    /** Specchio di android.security.KeyStoreException (API 33) con gli indicatori di AOSP. */
    private class FintaKeyStoreException(val transient: Boolean, val system: Boolean, val auth: Boolean, val code: Int) :
        Exception("Keystore")

    private fun corrotta(e: Throwable): Boolean =
        (e.cause as? FintaKeyStoreException)?.let { keystoreKeyCorrupted(it.transient, it.system, it.auth, it.code) } ?: false

    private fun getEntryFallito(causa: FintaKeyStoreException): Throwable =
        java.security.UnrecoverableKeyException("Failed to obtain information about key").apply { initCause(causa) }

    @Test fun indicazioneDelKeystoreSuAndroid13() {
        // Revisione N1: keystore2 che si riavvia dà SYSTEM_ERROR (solo IS_SYSTEM_ERROR, isTransientFailure falso):
        // la lettura è un errore passeggero, non «rifai l'accesso» al primo controllo.
        val sistema = FintaKeyStoreException(transient = false, system = true, auth = false, code = 4)
        assertEquals(CredentialRead.Failed("UnrecoverableKeyException"),
            readSavedCredential("cifrata", ::corrotta) { throw getEntryFallito(sistema) })
        // Codice generico senza indicatori (TOO_MANY_OPERATIONS, codici non mappati): passeggero anche lui.
        assertFalse(keystoreKeyCorrupted(transient = false, systemError = false, needsAuth = false, code = 10))
        assertFalse(keystoreKeyCorrupted(transient = false, systemError = false, needsAuth = false, code = 0))
        // Solo la chiave rovinata, non passeggera, non di sistema e senza sblocco, è permanente subito.
        assertTrue(keystoreKeyCorrupted(transient = false, systemError = false, needsAuth = false, code = KEYSTORE_ERROR_KEY_CORRUPTED))
        assertFalse(keystoreKeyCorrupted(transient = true, systemError = false, needsAuth = false, code = KEYSTORE_ERROR_KEY_CORRUPTED))
        assertFalse(keystoreKeyCorrupted(transient = false, systemError = true, needsAuth = false, code = KEYSTORE_ERROR_KEY_CORRUPTED))
        assertFalse(keystoreKeyCorrupted(transient = false, systemError = false, needsAuth = true, code = KEYSTORE_ERROR_KEY_CORRUPTED))
        val rovinata = FintaKeyStoreException(transient = false, system = false, auth = false, code = KEYSTORE_ERROR_KEY_CORRUPTED)
        assertEquals(CredentialRead.Unreadable, readSavedCredential("cifrata", ::corrotta) { throw getEntryFallito(rovinata) })
        // Senza causa (prima di Android 13 o eccezione senza KeyStoreException): decide il limite.
        assertFalse(isPermanentDecryptError(java.security.UnrecoverableKeyException("load")))
        // I casi certi restano permanenti in ogni caso.
        assertTrue(isPermanentDecryptError(javax.crypto.AEADBadTagException("tag"), keyCorrupted = false))
    }

    @Test fun indicazioneDelKeystoreSoloPerLaChiaveRovinata() {
        val st = kotlin("Store.kt")
        assertFalse(st.contains("keystoreTransientHint"))
        assertFalse(kotlin("ControlloLogic.kt").contains("transientHint == false"))
        assertTrue(st.contains("keystoreKeyCorrupted(k.isTransientFailure, k.isSystemError, k.requiresUserAuthentication(), k.numericErrorCode)"))
    }

    @Test fun letturaDellaCredenzialeSalvata() {
        val lette = mutableListOf<String>()
        assertEquals(CredentialRead.Missing, readSavedCredential(null) { lette += it; "x" })
        assertEquals(emptyList<String>(), lette)   // niente di salvato: niente decifratura
        assertEquals(CredentialRead.Readable("sk"), readSavedCredential("cifrata") { "sk" })
        assertEquals(CredentialRead.Unreadable, readSavedCredential("cifrata") { throw javax.crypto.AEADBadTagException("tag") })
        assertEquals(CredentialRead.Unreadable, readSavedCredential("%%%") { throw IllegalArgumentException("bad base-64") })
        assertEquals(CredentialRead.Failed("KeyStoreException"),
            readSavedCredential("cifrata") { throw java.security.KeyStoreException("occupato") })
        assertEquals(CredentialRead.Failed("ProviderException"),
            readSavedCredential("cifrata") { throw java.security.ProviderException("keystore2") })
        assertEquals(CredentialRead.Failed("UnrecoverableKeyException"),
            readSavedCredential("cifrata") { throw java.security.UnrecoverableKeyException("load") })
        assertEquals(CredentialRead.Unreadable,
            readSavedCredential("cifrata", { true }) { throw java.security.UnrecoverableKeyException("load") })
        assertEquals(CredentialRead.Failed("UnrecoverableKeyException"),
            readSavedCredential("cifrata", { false }) { throw java.security.UnrecoverableKeyException("load") })
    }

    @Test fun erroreDelKeystorePasseggeroSenzaAvviso() {
        val plan = CredentialPlan(readable = emptyList(), unreadable = emptyList(), failed = listOf("codex" to "KeyStoreException"))
        val r = credentialIssues(plan, warned = emptySet(), errors = emptyMap())
        assertEquals(emptyList<String>(), r.notify)
        assertEquals(emptySet<String>(), r.warned)   // authWarned non cambia
        assertTrue(r.errors.getValue("codex").contains("KeyStoreException"))
        assertFalse(r.errors.getValue("codex") == UNREADABLE_CREDENTIAL_TEXT)
        val gia = credentialIssues(plan, warned = setOf("codex"), errors = emptyMap())
        assertEquals(setOf("codex"), gia.warned)
    }

    /** Un controllo: piano, serie e istanti salvati, errori e avvisi come in UsageWorker. */
    private class Giri(val ids: List<String>) {
        var streaks = emptyMap<String, Int>()
        var since = emptyMap<String, Long>()
        var warned = emptySet<String>()
        var errors = emptyMap<String, String>()
        fun giro(nowMs: Long, read: (String) -> CredentialRead): Pair<CredentialPlan, Int> {
            val plan = credentialPlan(ids, read, streaks, since, nowMs)
            streaks = plan.streaks; since = plan.failSince
            val r = credentialIssues(plan, warned, errors)
            warned = r.warned; errors = r.errors
            return plan to r.notify.size
        }
    }

    private val minuto = 60_000L

    @Test fun erroriPasseggeriDiFilaDiventanoNonLeggibiliAlTerzo() {
        val ids = listOf("codex")
        val rotta: (String) -> CredentialRead = { CredentialRead.Failed("IllegalBlockSizeException") }
        val g = Giri(ids)
        val notifiche = mutableListOf<Int>()
        for (giro in 1..4) {
            // controllo periodico ogni 15 minuti: il terzo cade 30 minuti dopo il primo errore
            val (plan, n) = g.giro((giro - 1) * 15 * minuto, rotta)
            notifiche += n
            if (giro < 3) {
                assertEquals(listOf("codex" to "IllegalBlockSizeException"), plan.failed)
                assertTrue(g.errors.getValue("codex").contains("se continua, rifai l'accesso"))
            } else {
                assertEquals(listOf("codex"), plan.unreadable)   // dal terzo di fila e dopo 30 minuti: non leggibile
                assertEquals(mapOf("codex" to "IllegalBlockSizeException"), plan.stuck)
                // Revisione N5: testo apposito, non «telefono nuovo o dati ripristinati».
                assertEquals(credentialStuckText("IllegalBlockSizeException"), g.errors["codex"])
            }
            assertEquals(0L, g.since["codex"])   // l'istante resta quello del primo errore
            assertEquals(minOf(giro, CREDENTIAL_FAIL_LIMIT), g.streaks["codex"])   // la serie non supera il limite
        }
        assertEquals(listOf(0, 0, 1, 0), notifiche)   // una notifica sola, al terzo controllo
        // Una lettura riuscita azzera serie e istante: poi si ricomincia da uno, adesso.
        val ok = credentialPlan(ids, { CredentialRead.Readable("sk") }, g.streaks, g.since, 50 * minuto)
        assertEquals(emptyMap<String, Int>(), ok.streaks)
        assertEquals(emptyMap<String, Long>(), ok.failSince)
        val dopo = credentialPlan(ids, rotta, ok.streaks, ok.failSince, 60 * minuto)
        assertEquals(mapOf("codex" to 1), dopo.streaks)
        assertEquals(mapOf("codex" to 60 * minuto), dopo.failSince)
        // Assente o non leggibile subito: nessuna serie.
        assertEquals(emptyMap<String, Int>(), credentialPlan(ids, { CredentialRead.Missing }, mapOf("codex" to 2), mapOf("codex" to 0L), minuto).streaks)
        assertEquals(emptyMap<String, Long>(), credentialPlan(ids, { CredentialRead.Unreadable }, mapOf("codex" to 2), mapOf("codex" to 0L), minuto).failSince)
        // Limite e tempo diversi
        assertEquals(listOf("codex"), credentialPlan(ids, rotta, emptyMap(), emptyMap(), 0L, limit = 1, minMs = 0L).unreadable)
    }

    @Test fun treTocchiInUnMinutoNonNotificano() {
        // Revisione N4: «Aggiorna ora» tre volte in un minuto con un errore passeggero del Keystore: solo «riprovo».
        val g = Giri(listOf("codex"))
        val rotta: (String) -> CredentialRead = { CredentialRead.Failed("UnrecoverableKeyException") }
        val notifiche = listOf(0L, 20_000L, 40_000L, 59_000L).map { g.giro(it, rotta) }
        assertEquals(listOf(0, 0, 0, 0), notifiche.map { it.second })
        assertTrue(notifiche.all { it.first.unreadable.isEmpty() && it.first.failed.size == 1 })
        assertFalse(g.errors.getValue("codex") == UNREADABLE_CREDENTIAL_TEXT)
        // Con 3 errori (anche di più) e oltre 30 minuti dal primo: una notifica sola, poi più niente.
        val dopo = listOf(29 * minuto, 31 * minuto, 46 * minuto, 61 * minuto).map { g.giro(it, rotta).second }
        assertEquals(listOf(0, 1, 0, 0), dopo)
        assertEquals(0L, g.since["codex"])
        assertEquals(CREDENTIAL_FAIL_LIMIT, g.streaks["codex"])
        // Orologio tornato indietro: l'istante nel futuro riparte da adesso, nessun avviso.
        val indietro = credentialPlan(listOf("codex"), rotta, mapOf("codex" to 2), mapOf("codex" to 90 * minuto), 10 * minuto)
        assertEquals(mapOf("codex" to 10 * minuto), indietro.failSince)
        assertEquals(emptyList<String>(), indietro.unreadable)
        // Serie di prima senza istante (versione precedente): si conta da adesso.
        val vecchia = credentialPlan(listOf("codex"), rotta, mapOf("codex" to 5), emptyMap(), 10 * minuto)
        assertEquals(mapOf("codex" to 10 * minuto), vecchia.failSince)
        assertEquals(emptyList<String>(), vecchia.unreadable)
    }

    @Test fun serieDegliErroriSalvataEAzzerata() {
        val st = kotlin("Store.kt")
        val set = corpo(st, "fun setCredential(provider: String")
        assertTrue(set.contains("e.remove(\"cred_fail_\$provider\")"))
        assertTrue(set.contains("e.remove(\"\$FAIL_SINCE\$provider\")"))
        assertTrue(st.contains("const val FAIL_SINCE = \"cred_fail_since_\""))
        val forget = corpo(st, "fun forgetAccount(id: String)")
        assertTrue(forget.contains("credentialFailStreaks = credentialFailStreaks - id"))
        assertTrue(forget.contains("credentialFailSince = credentialFailSince - id"))
        // Le chiavi «cred_fail_since_» non sono serie: il setter delle serie non le cancella.
        assertTrue(st.contains("private fun isFailStreakKey(k: String): Boolean = k.startsWith(\"cred_fail_\") && !k.startsWith(FAIL_SINCE)"))
        val w = kotlin("UsageWorker.kt")
        assertTrue(w.contains("store.credentialFailSince, now.toEpochMilli())"))
        assertTrue(w.contains("store.credentialFailStreaks = plan.streaks"))
        assertTrue(w.contains("store.credentialFailSince = plan.failSince"))
    }

    @Test fun chiaveRottaSiRigeneraSoloPerGliErroriDellaChiave() {
        assertTrue(shouldRegenerateKey(java.security.UnrecoverableKeyException("load")))
        assertTrue(shouldRegenerateKey(KeyPermanentlyInvalidatedException()))
        for (e in listOf(java.security.KeyStoreException("occupato"), java.security.ProviderException("keystore2"),
                java.security.InvalidKeyException("x"), javax.crypto.AEADBadTagException("tag"), IllegalStateException("x"))) {
            assertFalse(e.javaClass.simpleName, shouldRegenerateKey(e))
        }
    }

    @Test fun cifraturaConLaChiaveRigenerataUnaVolta() {
        // Chiave che non si carica mai: pausa e secondo tentativo (può essere passeggero), poi chiave nuova e un'ultima prova.
        var tentativi = 0
        var rigenerata = 0
        var pause = 0
        val r = withKeyRecovery(true, { tentativi++; if (rigenerata == 0) throw java.security.UnrecoverableKeyException("load"); "cifrato" },
            { pause++ }) { rigenerata++ }
        assertEquals("cifrato", r)
        assertEquals(3, tentativi)
        assertEquals(1, rigenerata)
        assertEquals(2, pause)   // una pausa prima di ogni nuovo tentativo
        // Errore passeggero che passa al secondo tentativo: nessuna chiave nuova (le altre credenziali restano leggibili).
        tentativi = 0; rigenerata = 0; pause = 0
        assertEquals("ok", withKeyRecovery(true, { tentativi++; if (tentativi == 1) throw java.security.UnrecoverableKeyException("load"); "ok" },
            { pause++ }) { rigenerata++ })
        assertEquals(0, rigenerata)
        assertEquals(1, pause)
        // Altri errori: risalgono subito, nessuna pausa e nessuna chiave nuova.
        rigenerata = 0; pause = 0
        val e = runCatching { withKeyRecovery<String>(true, { throw java.security.KeyStoreException("occupato") }, { pause++ }) { rigenerata++ } }.exceptionOrNull()
        assertTrue(e is java.security.KeyStoreException)
        assertEquals(0, rigenerata)
        assertEquals(0, pause)
        // Chiave nuova che non va neanche lei: l'errore risale, una rigenerazione sola.
        rigenerata = 0
        val f = runCatching { withKeyRecovery<String>(true, { throw KeyPermanentlyInvalidatedException() }) { rigenerata++ } }.exceptionOrNull()
        assertTrue(f is KeyPermanentlyInvalidatedException)
        assertEquals(1, rigenerata)
    }

    @Test fun rinnovoDelTokenNonRigeneraMaiLaChiave() {
        // Revisione N2: dal controllo (updateCredentialSe) la chiave non si cancella mai; l'errore risale dopo due tentativi.
        var tentativi = 0
        var rigenerata = 0
        var pause = 0
        val e = runCatching {
            withKeyRecovery<String>(false, { tentativi++; throw java.security.UnrecoverableKeyException("load") }, { pause++ }) { rigenerata++ }
        }.exceptionOrNull()
        assertTrue(e is java.security.UnrecoverableKeyException)
        assertEquals(2, tentativi)
        assertEquals(1, pause)
        assertEquals(0, rigenerata)
        // Errore passeggero: il secondo tentativo, dopo la pausa, va.
        tentativi = 0
        assertEquals("ok", withKeyRecovery(false, { tentativi++; if (tentativi == 1) throw java.security.UnrecoverableKeyException("load"); "ok" }) { rigenerata++ })
        assertEquals(0, rigenerata)
        assertTrue(KEY_RETRY_PAUSE_MS in 100L..250L)
    }

    @Test fun cryptoCifraConLaChiaveRigenerata() {
        val st = kotlin("Store.kt")
        val crypto = corpo(st, "private object Crypto")
        assertTrue(crypto.contains("withKeyRecovery(allowRegenerate, { encryptOnce(plain) }, { Thread.sleep(KEY_RETRY_PAUSE_MS) })"))
        assertTrue(crypto.contains("deleteEntry(ALIAS)"))
        // Solo l'azione dell'utente può rigenerare; il rinnovo del token nel controllo mai (revisione N2).
        assertTrue(corpo(st, "fun setCredential(provider: String").contains("Crypto.encrypt(value.trim(), allowRegenerate = true)"))
        assertTrue(corpo(st, "fun updateCredentialSe(provider: String").contains("Crypto.encrypt(value.trim(), allowRegenerate = false)"))   // rev. 7, P1
        assertEquals(2, Regex("""Crypto\.encrypt\(""").findAll(st).count())
    }

    @Test fun cryptoUnSoloLockPerChiaveCifraturaEDecifratura() {
        // Revisione N3: encrypt (con la rigenerazione) e decrypt (con la creazione «se manca» di key()) sotto lo stesso lock.
        // Rev. 7 (M2, D44): il lock è un ReentrantLock equo.
        val crypto = corpo(kotlin("Store.kt"), "private object Crypto")
        assertTrue(crypto.contains("private val lock = java.util.concurrent.locks.ReentrantLock(true)"))
        assertTrue(crypto.contains("fun encrypt(plain: String, allowRegenerate: Boolean): String = lock.withLock {"))
        assertTrue(crypto.contains("fun decrypt(encoded: String): String = lock.withLock {"))
        // key() solo in encryptOnce (chiamata solo da encrypt) e in decrypt; deleteEntry solo in encrypt.
        assertEquals(2, Regex("""lock\.withLock \{""").findAll(crypto).count())
        assertEquals(3, Regex("""\bkey\(\)""").findAll(crypto).count())   // definizione + encryptOnce + decrypt
        assertEquals(2, Regex("""encryptOnce\(""").findAll(crypto).count())   // definizione + encrypt
        assertTrue(corpo(crypto, "private fun encryptOnce(").contains("key()"))
        assertTrue(corpo(crypto, "fun decrypt(encoded: String)").contains("key()"))
    }

    @Test(timeout = 10_000) fun dueCifratureInParalleloConLaChiaveRottaSottoLoStessoLock() {   // mod. 67 (N11): attese con limite
        // Lo scenario della revisione (Demo.kt, caso 2) con il lock: la seconda cifratura trova la chiave già nuova e
        // non la rigenera di nuovo, quindi le due credenziali restano leggibili con la stessa chiave.
        val ks = object {
            var key: Int? = 1; var broken = true; var next = 2
            @Synchronized fun getOrCreate(): Int {
                val k = key
                if (k != null) { if (broken) throw java.security.UnrecoverableKeyException("load"); return k }
                return next++.also { key = it }
            }
            @Synchronized fun delete() { key = null; broken = false }
        }
        val lock = Any()
        val barrier = java.util.concurrent.CountDownLatch(1)
        var a = 0; var b = 0
        val pronti = java.util.concurrent.TimeUnit.SECONDS
        val t1 = Thread { barrier.await(5, pronti); a = synchronized(lock) { withKeyRecovery(true, { ks.getOrCreate() }) { ks.delete() } } }
        val t2 = Thread { barrier.await(5, pronti); b = synchronized(lock) { withKeyRecovery(true, { ks.getOrCreate() }) { ks.delete() } } }
        t1.start(); t2.start(); barrier.countDown(); t1.join(5_000); t2.join(5_000)
        assertFalse("thread ancora vivi", t1.isAlive || t2.isAlive)
        assertEquals(a, b)
        assertEquals(ks.key, a)
    }

    @Test fun storeClassificaGliErroriDiDecifratura() {
        val st = kotlin("Store.kt")
        assertFalse(st.contains("runCatching { Crypto.decrypt(it) }.getOrNull()"))
        assertTrue(st.contains("readSavedCredential(prefs.getString(\"cred_\$provider\", null), ::keystoreSaysCorrupted)"))
        assertTrue(st.contains("if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false"))
        val w = kotlin("UsageWorker.kt")
        assertTrue(w.contains("for ((id, _) in plan.failed) kept += previous.filter { ownsWindow(id, it) }"))
        assertTrue(w.contains("+ plan.failed.map { it.first }"))
    }

    @Test fun testoDellaCredenzialeNonLeggibile() {
        assertTrue(UNREADABLE_CREDENTIAL_TEXT.contains("non si può più leggere"))
        assertTrue(UNREADABLE_CREDENTIAL_TEXT.contains("rifai l'accesso"))
        // Revisione N5: dopo errori ripetuti del Keystore un testo diverso, con la classe dell'errore.
        val t = credentialStuckText("UnrecoverableKeyException")
        assertTrue(t.contains("non si legge da un po'"))
        assertTrue(t.contains("UnrecoverableKeyException"))
        assertTrue(t.contains("rifai l'accesso"))
        assertFalse(t.contains("telefono nuovo"))
        // Una non leggibile subito (chiave diversa) tiene il suo testo anche accanto a una arrivata al limite.
        val plan = CredentialPlan(emptyList(), listOf("codex", "claude"), stuck = mapOf("claude" to "UnrecoverableKeyException"))
        val r = credentialIssues(plan, emptySet(), emptyMap())
        assertEquals(UNREADABLE_CREDENTIAL_TEXT, r.errors["codex"])
        assertEquals(t, r.errors["claude"])
        assertEquals(listOf("codex", "claude"), r.notify)
    }

    @Test fun commentoSullaChiaveInvalidata() {
        // Revisione N5: in getEntry AOSP la trasforma in UnrecoverableKeyException senza causa: passa per il limite.
        val c = kotlin("ControlloLogic.kt")
        assertFalse(c.contains("«false» rende\n * permanente subito"))
        assertTrue(c.contains("in getEntry AOSP la trasforma in UnrecoverableKeyException senza"))
    }

    @Test fun credenzialeNonSalvataNonChiudeLApp() {
        // Revisione N5: un errore di cifratura va a onError (Toast) e dà falso; l'annullamento risale.
        val errori = mutableListOf<String>()
        assertTrue(salvaCredenziale({}) { errori += it.javaClass.simpleName })
        assertFalse(salvaCredenziale({ throw java.security.ProviderException("keystore2") }) { errori += it.javaClass.simpleName })
        assertFalse(salvaCredenziale({ throw java.security.KeyStoreException("deleteEntry") }) { errori += it.javaClass.simpleName })
        assertEquals(listOf("ProviderException", "KeyStoreException"), errori)
        val annullato = runCatching { salvaCredenziale({ throw java.util.concurrent.CancellationException("x") }) {} }.exceptionOrNull()
        assertTrue(annullato is java.util.concurrent.CancellationException)
        assertEquals("Non riesco a salvare la credenziale: riprova.", CREDENTIAL_SAVE_FAILED_TEXT)
    }

    @Test fun schermateSalvanoLaCredenzialeDentroUnTry() {
        // Ogni setCredential con un valore (che cifra) passa da salvaCredenziale (rev. 7: salvaCredenzialeSuIo); con null non cifra.
        for (nome in listOf("MainActivity.kt", "LoginActivity.kt")) {
            val src = kotlin(nome)
            val chiamate = src.lines().filter { it.contains("setCredential(") }
            val conValore = chiamate.filter { !Regex("""setCredential\(.*, null\)""").containsMatchIn(it) }
            assertTrue(nome, conValore.isNotEmpty())
            for (riga in conValore) assertTrue("$nome: $riga", riga.contains("salvaCredenzialeSuIo({") && riga.contains("{ credenzialeNonSalvata() }"))
            assertTrue(nome, src.contains("Toast.makeText(this, CREDENTIAL_SAVE_FAILED_TEXT, Toast.LENGTH_LONG).show()"))
        }
        assertEquals(2, kotlin("LoginActivity.kt").lines().count { it.contains("done = false   // revisione N5") })
    }

    @Test fun backupEPassaggioEscludonoTuttiIDatiDellApp() {
        val xml = sorgente("res/xml/data_extraction_rules.xml")
        for (sezione in listOf("cloud-backup", "device-transfer")) {
            val corpo = Regex("<$sezione>(.*?)</$sezione>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)
                ?: throw AssertionError("sezione <$sezione> mancante")
            // «root» contiene app_webview/ (cookie e localStorage dei login nella WebView). L'app non usa lo storage
            // protetto del dispositivo (createDeviceProtectedStorageContext, directBootAware): niente domini device_*.
            for ((dominio, percorso) in listOf("root" to ".", "sharedpref" to ".", "sharedpref" to "usageai.xml", "file" to ".",
                    "database" to ".", "file" to "storico.txt", "file" to "storico.txt.tmp", "file" to "diag.log",
                    "file" to "diag.log.tmp")) {
                assertTrue("<$sezione> non esclude $dominio $percorso",
                    Regex("""<exclude\s+domain="$dominio"\s+path="${Regex.escape(percorso)}"\s*/>""").containsMatchIn(corpo))
            }
            assertFalse("<$sezione> non deve includere niente", corpo.contains("<include"))
        }
    }

    @Test fun lAppNonUsaLoStorageProtettoDelDispositivo() {
        // Se un giorno lo usasse, servirebbero anche device_root, device_file, device_database e device_sharedpref.
        val manifest = sorgente("AndroidManifest.xml")
        assertFalse(manifest.contains("directBootAware"))
        val dir = listOf("src/main/java", "app/src/main/java", "android/app/src/main/java").map { File(it) }.first { it.isDirectory }
        val usi = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.readText(Charsets.UTF_8).contains("createDeviceProtectedStorageContext") }.toList()
        assertEquals(emptyList<File>(), usi)
    }

    @Test fun credenzialeNonLeggibileNotificataUnaVoltaSola() {
        val plan = CredentialPlan(readable = listOf("claude" to "sk"), unreadable = listOf("codex", "claude:@2"))
        // Prima volta: errore e una notifica per ognuna.
        val primo = credentialIssues(plan, warned = setOf("cursor"), errors = mapOf("cursor" to "Accesso scaduto"))
        assertEquals(listOf("codex", "claude:@2"), primo.notify)
        assertEquals(setOf("cursor", "codex", "claude:@2"), primo.warned)
        assertEquals(UNREADABLE_CREDENTIAL_TEXT, primo.errors["codex"])
        assertEquals(UNREADABLE_CREDENTIAL_TEXT, primo.errors["claude:@2"])
        assertEquals("Accesso scaduto", primo.errors["cursor"])   // gli altri errori restano
        // Secondo controllo: l'errore resta, nessuna notifica nuova.
        val secondo = credentialIssues(plan, primo.warned, primo.errors)
        assertEquals(emptyList<String>(), secondo.notify)
        assertEquals(UNREADABLE_CREDENTIAL_TEXT, secondo.errors["codex"])
        // setCredential("codex") e forgetAccount("claude:@2") tolgono l'id da authWarned (Store.kt): di nuovo una.
        val terzo = credentialIssues(plan, secondo.warned - "codex" - "claude:@2", secondo.errors)
        assertEquals(listOf("codex", "claude:@2"), terzo.notify)
    }

    @Test fun cambiareOTogliereLaCredenzialeRiattivaLAvviso() {
        val st = kotlin("Store.kt")
        assertTrue(corpo(st, "fun setCredential(provider: String").contains("authWarned = authWarned - provider"))
        assertTrue(corpo(st, "fun forgetAccount(id: String)").contains("authWarned = authWarned - id"))
    }

    @Test fun controlloSegnalaLeCredenzialiNonLeggibili() {
        val w = kotlin("UsageWorker.kt")
        assertTrue(w.contains("credentialPlan(all.map { it.id }, store::readCredential, store.credentialFailStreaks,"))
        assertFalse(w.contains(".mapNotNull { s -> store.credential("))
        assertTrue(w.contains("credentialIssues(plan, warned, errors)"))
        assertTrue(w.contains("+ plan.unreadable"))
    }

    // ---------- A2, A3: rinnovo non annullabile, KEEP, «Aggiorna ora» fuori dal thread principale ----------

    /** Il corpo di una funzione: dalla riga con [firma] alla prima riga che chiude allo stesso rientro. */
    private fun corpo(testo: String, firma: String): String {
        val righe = testo.lines()
        val i = righe.indexOfFirst { it.contains(firma) }
        if (i < 0) throw AssertionError("funzione non trovata: $firma")
        val rientro = righe[i].takeWhile { it == ' ' }
        val fine = (i + 1 until righe.size).firstOrNull { righe[it] == "$rientro}" } ?: righe.lastIndex
        return righe.subList(i, fine + 1).joinToString("\n")
    }

    @Test fun unToccoSulWidgetNonAnnullaIlControlloInCorso() {
        val w = kotlin("UsageWorker.kt")
        assertTrue(w.contains("ExistingWorkPolicy.KEEP"))
        assertFalse(w.contains("ExistingWorkPolicy.REPLACE"))
    }

    @Test fun aggiornaOraGiraNelloScopeDellAppSullIO() {
        val w = kotlin("UsageWorker.kt")
        val f = corpo(w, "fun checkFromUi(context: Context, done: () -> Unit)")
        assertTrue(f.contains("appScope.launch"))
        assertTrue(f.contains("withContext(Dispatchers.Main) { done() }"))
        assertTrue(w.contains("private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)"))
        val refresh = corpo(kotlin("MainActivity.kt"), "private fun refresh()")
        assertTrue(refresh.contains("UsageChecker.checkFromUi("))
        assertFalse(refresh.contains("UsageChecker.check("))
        assertFalse(refresh.contains("scope.launch"))
    }

    @Test fun aggiornaOraNonTieneVivaLaSchermata() {
        val refresh = corpo(kotlin("MainActivity.kt"), "private fun refresh()")
        assertTrue(refresh.contains("java.lang.ref.WeakReference(this)"))
        val lambda = refresh.substringAfter("UsageChecker.checkFromUi(")
        assertTrue(lambda.contains("ref.get()?.afterRefresh()"))
        // Nella lambda niente campi o metodi della schermata: solo il riferimento debole.
        for (nome in listOf("refreshButton", "render()", "isFinishing", "this@")) assertFalse(nome, lambda.contains(nome))
    }

    @Test fun rinnoviDiCodexEGrokNonAnnullabili() {
        val s = kotlin("Services.kt")
        // mod. 67 (N8): Codex e Grok passano da rinnovaESalvaSeInvariata, che usa rinnovaSenzaAnnullare
        assertEquals(2, Regex("""rinnovaESalvaSeInvariata\(""").findAll(s).count())
        assertTrue(corpo(kotlin("RinnovoLogic.kt"), "suspend fun <T> rinnovaESalvaSeInvariata(").contains("rinnovaSenzaAnnullare("))
        // Il salvataggio del token rinnovato sta solo dentro la lambda del rinnovo.
        assertFalse(s.contains("store.updateCredential(id, token.toCredential())"))
        assertFalse(s.contains("store.updateCredential(id, oauth.toCredential())"))
        assertEquals(2, Regex("""\{ store\.updateCredentialSe\(id, it, grezza\) \}""").findAll(s).count())   // rev. 7, P1 e P2; mod. 67
    }

    // ---------- A4: ogni passo dopo il salvataggio dello stato protetto da solo ----------

    @Test fun passoProtettoRegistraLErroreEFaPartireIlPassoDopo() {
        val errori = mutableListOf<Pair<String, String>>()
        val log: (String, Throwable) -> Unit = { n, e -> errori += n to e.javaClass.simpleName }
        val fatti = mutableListOf<String>()
        val a: Int? = passoProtetto("Avvisi dei saldi", log) { throw IllegalStateException("rotto") }
        passoProtetto("Notifiche", log) { fatti += "notifiche" }
        assertEquals(null, a)
        assertEquals(listOf("Avvisi dei saldi" to "IllegalStateException"), errori)
        assertEquals(listOf("notifiche"), fatti)
        assertEquals(42, passoProtetto("Widget", log) { 42 })
    }

    @Test fun passoProtettoLasciaRisalireLAnnullamento() {
        val errori = mutableListOf<String>()
        val e = runCatching {
            passoProtetto("Widget", { n, _ -> errori += n }) { throw kotlinx.coroutines.CancellationException("annullato") }
        }.exceptionOrNull()
        assertTrue(e is java.util.concurrent.CancellationException)
        assertTrue(errori.isEmpty())
    }

    @Test fun dopoIlSalvataggioDelloStatoOgniPassoEProtetto() {
        val w = kotlin("UsageWorker.kt")
        val dopo = w.substringAfter("store.state = newState")
        for (chiamata in listOf("AlertDelivery.deliver(", "SaldiAvvisi.check(", "AvvisiPiu.check(",
                "UsageWidget.updateAll(context)", "LiveSurfaces.afterCheck(", "Orologio.afterCheck(", "ResetAlarm.update(",
                "Storico.registra(")) {
            val righe = dopo.lines().filter { it.contains(chiamata) }
            assertTrue("$chiamata non trovata dopo store.state = newState", righe.isNotEmpty())
            for (r in righe) assertTrue("$chiamata non protetta: $r", r.contains("passoProtetto("))
        }
    }

    // ---------- A6: ore di silenzio per il disservizio e il riepilogo del lunedì (stessi casi di Windows) ----------

    private val rome: ZoneId = ZoneId.of("Europe/Rome")
    private fun romeAt(y: Int, mo: Int, d: Int, hh: Int, mm: Int = 0): Instant =
        ZonedDateTime.of(y, mo, d, hh, mm, 0, 0, rome).toInstant()

    @Test fun disservizioNelSilenzioAspettaEArrivaSeAncoraGrave() {
        var r = statusAlertAfterQuiet("claude", true, StatusLevel.MAJOR, true, emptySet())
        assertEquals(StatusAlertRoute(false, setOf("claude")), r)
        r = statusAlertAfterQuiet("claude", false, StatusLevel.MAJOR, true, r.pending)   // ancora grave nel silenzio
        assertEquals(StatusAlertRoute(false, setOf("claude")), r)
        r = statusAlertAfterQuiet("claude", false, StatusLevel.MAJOR, false, r.pending)  // fine del silenzio
        assertEquals(StatusAlertRoute(true, emptySet()), r)
        r = statusAlertAfterQuiet("claude", false, StatusLevel.MAJOR, false, r.pending)  // controllo dopo
        assertEquals(StatusAlertRoute(false, emptySet()), r)
    }

    @Test fun disservizioFinitoNelSilenzioNonArriva() {
        var r = statusAlertAfterQuiet("claude", true, StatusLevel.MAJOR, true, setOf("codex"))
        r = statusAlertAfterQuiet("claude", false, StatusLevel.MINOR, true, r.pending)
        assertEquals(StatusAlertRoute(false, setOf("codex")), r)
        r = statusAlertAfterQuiet("claude", false, StatusLevel.MINOR, false, r.pending)
        assertFalse(r.post)
        assertFalse("claude" in r.pending)
    }

    @Test fun fuoriDalSilenzioComePrima() {
        assertEquals(StatusAlertRoute(true, emptySet()), statusAlertAfterQuiet("claude", true, StatusLevel.MAJOR, false, emptySet()))
        assertEquals(StatusAlertRoute(false, emptySet()), statusAlertAfterQuiet("claude", false, StatusLevel.MAJOR, false, emptySet()))
        assertEquals(StatusAlertRoute(false, emptySet()), statusAlertAfterQuiet("claude", false, StatusLevel.NONE, false, emptySet()))
    }

    @Test fun riepilogoDelLunediDopoLeOreDiSilenzio() {
        val lungo = QuietHours(true, 22, 10)
        assertEquals("2026-W49", weeklySummaryDue(romeAt(2026, 11, 30, 10, 30), null, lungo, rome))   // prima si perdeva
        assertEquals(null, weeklySummaryDue(romeAt(2026, 11, 30, 9, 30), null, lungo, rome))           // ancora silenzio
        assertEquals(null, weeklySummaryDue(romeAt(2026, 11, 30, 7, 59), null, QuietHours(), rome))
        assertEquals("2026-W49", weeklySummaryDue(romeAt(2026, 11, 30, 15, 0), null, QuietHours(), rome))
        assertEquals(null, weeklySummaryDue(romeAt(2026, 12, 1, 10, 30), null, lungo, rome))           // martedì
        assertEquals(null, weeklySummaryDue(romeAt(2026, 11, 30, 10, 30), "2026-W49", lungo, rome))
    }

    @Test fun statoDeiServiziUsaLAttesaDelleOreDiSilenzio() {
        val s = kotlin("ServiceStatus.kt")
        assertTrue(s.contains("statusAlertAfterQuiet(src.provider, notify, next.level, quiet, pending)"))
        assertTrue(s.contains("StatusPrefs.setPending(context, pending.filter { it in activeIds }.toSet())"))
        val alert = corpo(s, "private fun alert(context: Context")
        assertFalse(alert.contains("isQuiet("))
        assertTrue(kotlin("MainActivity.kt").contains("Riepilogo del lunedì (dalle 8, senza suono)"))
    }

    // ---------- A7: niente decifrature nella schermata; stato dei servizi anche con i soli account ----------

    @Test fun statoDeiServiziContaAncheISoliAccount() {
        val accesi = setOf("claude", "codex")
        val salvate = setOf("claude:@2", "cursor", "gemini:@3")
        val ids = statusActiveIds(listOf("claude", "codex", "cursor", "gemini"), listOf("claude:@2", "gemini:@3"),
            { it in accesi }, { it in salvate })
        assertEquals(setOf("claude"), ids)   // solo l'account in più: c'è; cursor e gemini spenti; codex senza credenziali
        assertEquals(setOf("codex"), statusActiveIds(listOf("codex"), emptyList(), { true }, { it == "codex" }))
        assertEquals(emptySet<String>(), statusActiveIds(listOf("codex"), listOf("claude:@2"), { true }, { it == "claude:@2" }))
    }

    @Test fun schermataEStatoDeiServiziSenzaDecifrature() {
        val render = corpo(kotlin("MainActivity.kt"), "private fun render()")
        assertFalse(render.contains("store.credential("))
        assertTrue(render.contains("store.hasCredential(s.id)"))
        val active = corpo(kotlin("ServiceStatus.kt"), "fun activeIds(context: Context)")
        assertFalse(active.contains("store.credential("))
        assertTrue(active.contains("statusActiveIds("))
    }

    // ---------- A8, A9: righe del registro con ora e formato; resti morti ----------

    @Test fun avvisiInPiuScrivonoNelRegistroConOraEFormato() {
        val a = kotlin("AvvisiPiu.kt")
        assertFalse(a.contains("DiagLog.internal(context, \""))
        for (testo in listOf("Avvisi della riserva", "Avviso «molto spazio»", "Riepilogo del lunedì", "Intervallo della previsione")) {
            assertTrue(testo, a.contains("DiagLog.internal(context, surfaceErrorLine(now, \"$testo\", it.javaClass.simpleName))"))
        }
    }

    @Test fun updaterNonScriveLUltimoControlloMaiLetto() {
        assertFalse(kotlin("Updater.kt").contains("last_check_ms"))
    }
}
