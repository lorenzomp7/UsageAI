package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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

    @Test fun credentialPlanSeparaLeggibiliNonLeggibiliEAssenti() {
        val salvate = mapOf("claude" to "cifrata-ok", "codex" to "cifrata-rotta", "claude:@2" to "cifrata-ok")
        val leggibili = mapOf("claude" to "sk-1", "claude:@2" to "sk-2")
        val p = credentialPlan(listOf("claude", "codex", "cursor", "claude:@2"), { it in salvate }, { leggibili[it] })
        assertEquals(listOf("claude" to "sk-1", "claude:@2" to "sk-2"), p.readable)
        assertEquals(listOf("codex"), p.unreadable)   // salvata ma non decifrabile: non si salta in silenzio
        // «cursor» non ha niente di salvato: né leggibile né da segnalare
        assertFalse("cursor" in p.unreadable || p.readable.any { it.first == "cursor" })
    }

    @Test fun credentialPlanNonDecifraLeAssenti() {
        val lette = mutableListOf<String>()
        credentialPlan(listOf("a", "b"), { it == "b" }) { lette += it; "x" }
        assertEquals(listOf("b"), lette)
    }

    @Test fun testoDellaCredenzialeNonLeggibile() {
        assertTrue(UNREADABLE_CREDENTIAL_TEXT.contains("non si può più leggere"))
        assertTrue(UNREADABLE_CREDENTIAL_TEXT.contains("rifai l'accesso"))
    }

    @Test fun backupEPassaggioEscludonoTuttiIDatiDellApp() {
        val xml = sorgente("res/xml/data_extraction_rules.xml")
        for (sezione in listOf("cloud-backup", "device-transfer")) {
            val corpo = Regex("<$sezione>(.*?)</$sezione>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)
                ?: throw AssertionError("sezione <$sezione> mancante")
            for ((dominio, percorso) in listOf("sharedpref" to ".", "sharedpref" to "usageai.xml", "file" to ".",
                    "database" to ".", "file" to "storico.txt", "file" to "storico.txt.tmp", "file" to "diag.log",
                    "file" to "diag.log.tmp")) {
                assertTrue("<$sezione> non esclude $dominio $percorso",
                    Regex("""<exclude\s+domain="$dominio"\s+path="${Regex.escape(percorso)}"\s*/>""").containsMatchIn(corpo))
            }
            assertFalse("<$sezione> non deve includere niente", corpo.contains("<include"))
        }
    }

    @Test fun controlloSegnalaLeCredenzialiNonLeggibili() {
        val w = kotlin("UsageWorker.kt")
        assertTrue(w.contains("credentialPlan(all.map { it.id }, store::hasCredential, store::credential)"))
        assertFalse(w.contains(".mapNotNull { s -> store.credential("))
        assertTrue(w.contains("errors[id] = UNREADABLE_CREDENTIAL_TEXT"))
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

    @Test fun rinnoviDiCodexEGrokNonAnnullabili() {
        val s = kotlin("Services.kt")
        assertEquals(2, Regex("""rinnovaSenzaAnnullare\(""").findAll(s).count())
        // Il salvataggio del token rinnovato sta solo dentro la lambda del rinnovo.
        assertFalse(s.contains("store.updateCredential(id, token.toCredential())"))
        assertFalse(s.contains("store.updateCredential(id, oauth.toCredential())"))
        assertEquals(2, Regex("""\{ store\.updateCredential\(id, it\.toCredential\(\)\) \}""").findAll(s).count())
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
}
