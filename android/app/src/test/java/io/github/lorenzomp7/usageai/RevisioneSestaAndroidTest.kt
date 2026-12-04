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
        assertTrue(w.contains("credentialPlan(all.map { it.id }, store::hasCredential, store::credential)"))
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
