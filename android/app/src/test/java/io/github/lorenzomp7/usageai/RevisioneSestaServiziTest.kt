package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Sesta revisione, servizi (B1): ogni correzione ha qui il test che fallisce senza di essa. Gli stessi casi sono in
 * windows/tests/test_revisione6_servizi.py.
 */
class RevisioneSestaServiziTest {

    /** Sorgente dell'app (regola 0.6: Gradle e run_kt.sh partono da android/app). */
    private fun sorgente(nome: String): String = listOf(
        "src/main/java/io/github/lorenzomp7/usageai/$nome",
        "app/src/main/java/io/github/lorenzomp7/usageai/$nome",
        "android/app/src/main/java/io/github/lorenzomp7/usageai/$nome",
    ).map { File(it) }.first { it.exists() }.readText()

    // --- S3: Windsurf «Accedi» non risalva una sessione scaduta ---------------------------------------------------

    private fun windsurfJson(session: String) = """{"devin_session_token":"$session","devin_auth1_token":"a1",""" +
        """"devin_account_id":"acc","devin_primary_org_id":"org"}"""

    @Test
    fun windsurfBundleIsNew_soloSeLaSessioneCambia() {
        val found = windsurfAuth(windsurfJson("NUOVA"))!!
        assertFalse(windsurfBundleIsNew(windsurfJson("NUOVA"), found))   // la sessione già salvata (scaduta)
        assertTrue(windsurfBundleIsNew(windsurfJson("VECCHIA"), found))  // rifatto l'accesso: token cambiato
        assertTrue(windsurfBundleIsNew(null, found))                      // niente di salvato
        assertTrue(windsurfBundleIsNew("non è json", found))
        assertTrue(windsurfBundleIsNew("{\"devin_session_token\":\"x\\ny\",\"devin_auth1_token\":\"a\"," +
            "\"devin_account_id\":\"b\",\"devin_primary_org_id\":\"c\"}", found))   // salvata illeggibile
    }

    @Test
    fun loginActivity_confrontaConLaCredenzialeSalvata() {
        val src = sorgente("LoginActivity.kt")
        // rev. 7 (M2): la credenziale salvata si decifra sull'I/O prima del confronto
        assertTrue(src.contains("withContext(Dispatchers.IO) { Store(applicationContext).credential(service.id) }"))
        assertTrue(src.contains("windsurfBundleIsNew(salvata, auth)"))
        assertTrue(src.contains("if (auth == null || !nuovo)"))
    }

    // --- S5 S8: Amp, mesi nel fuso del dispositivo e «login» solo senza righe --------------------------------------

    @Test
    fun amp_parolaLoginInUnNomeNonEAccessoScaduto() {
        val now = Instant.parse("2026-01-10T12:00:00Z")
        val ws = ampWindows("Amp Free: \$5/\$10 remaining\nWorkspace Login Crew: \$3 remaining", now, ZoneOffset.UTC)
        assertEquals(listOf("amp:free", "amp:ws:Login Crew"), ws.map { it.key })
    }

    @Test
    fun amp_senzaRigheEParolaDiLoginEAccessoScaduto() {
        val now = Instant.parse("2026-01-10T12:00:00Z")
        assertTrue(runCatching { ampWindows("Not logged in. Run amp login.", now, ZoneOffset.UTC) }
            .exceptionOrNull() is AuthException)
        val cambiata = runCatching { ampWindows("Signed in as utente\nlogin ok", now, ZoneOffset.UTC) }.exceptionOrNull()
        assertTrue(cambiata is ApiException && cambiata.formatChanged)
    }

    @Test
    fun amp_mesiSommatiNelFusoDelDispositivo() {
        val now = Instant.parse("2026-01-30T23:30:00Z")   // 31 gennaio 00:30 a Roma
        val roma = ZoneId.of("Europe/Rome")
        val (w) = ampWindows("Signed in as utente\nAmp Pro Tier: agent usage \$5 of \$10 remaining - resets upon " +
            "renewal in 1 month", now, roma)
        assertEquals(Instant.parse("2026-02-27T23:30:00Z"), w.resetsAt)   // 28 febbraio 00:30 a Roma, come Windows
    }

    // --- S6 S7: importi arrotondati uguali sulle due app, date senza fuso in UTC ---------------------------------

    @Test
    fun moneyText_mezzoPerEccessoSulNumeroDecimale() {
        val casi = listOf(0.125 to "0,13 \$", 1.005 to "1,01 \$", 2.675 to "2,68 \$", -0.125 to "-0,13 \$",
            49.585 to "49,59 \$", 0.005 to "0,01 \$", -0.004 to "0,00 \$", 1e16 to "10000000000000000,00 \$",
            1e30 to "1000000000000000000000000000000,00 \$", 1e308 to "1" + "0".repeat(308) + ",00 \$",
            Double.MAX_VALUE to "17976931348623157" + "0".repeat(292) + ",00 \$", 4.2 to "4,20 \$", 0.0 to "0,00 \$")
        for ((v, atteso) in casi) assertEquals("$v", atteso, moneyText(v, "USD"))
    }

    @Test
    fun moneyText_valoriNonFinitiNonLanciano() {
        assertEquals("NaN EUR", moneyText(Double.NaN, "EUR"))
        assertEquals("Infinity \$", moneyText(Double.POSITIVE_INFINITY, "USD"))
    }

    @Test
    fun parseInstant_dateSenzaFusoSonoUtcComeSuWindows() {
        assertEquals(Instant.parse("2026-12-05T10:00:00Z"), parseInstant("2026-12-05T10:00:00"))
        assertEquals(Instant.parse("2026-12-05T10:00:00Z"), parseInstant("2026-12-05 10:00:00"))
        assertEquals(Instant.parse("2026-12-05T00:00:00Z"), parseInstant("2026-12-05"))
        assertEquals(Instant.parse("2026-12-05T08:00:00Z"), parseInstant("2026-12-05T10:00:00+02:00"))
        assertEquals(Instant.parse("2026-12-05T10:00:00Z"), parseInstant("2026-12-05T10:00:00Z"))
        assertNull(parseInstant("ieri"))
        assertNull(parseInstant(" "))
    }

    @Test
    fun codex_scadenzaDeiResetSenzaFuso() {
        val now = Instant.parse("2026-04-30T23:30:00Z")
        val json = """{"available_count":1,"credits":[{"status":"available","expires_at":"2026-05-03T10:00:00"}]}"""
        val expiry = codexResetFirstExpiry(json, now)
        assertEquals(Instant.parse("2026-05-03T10:00:00Z"), expiry)
        val riga = UsageWindow("codex", "codex:resets", "Reset dei limiti disponibili", 0.0, null, null, note = "1")
        val (w) = withCodexResetExpiry(listOf(riga), expiry, ZoneOffset.UTC)
        assertEquals("1 (il primo scade il 03/05)", w.note)
        assertEquals(expiry, w.expiresAt)
    }

    // --- S9 S10: tipi strani allineati con Windows ---------------------------------------------------------------

    @Test
    fun zai_successFalsoSoloSeBooleano() {
        val now = Instant.parse("2026-04-30T12:00:00Z")
        val limiti = """"data":{"limits":[{"type":"TOKENS_LIMIT","percentage":42,"unit":3,"number":5}]}"""
        val (w) = Parsers.zai("""{"success":"false","msg":"x",$limiti}""", now)
        assertEquals(42.0, w.utilization, 0.0)
        assertTrue(runCatching { Parsers.zai("""{"success":false,"msg":"x",$limiti}""", now) }.exceptionOrNull()
            is ApiException)
    }

    @Test
    fun windsurf_unBooleanoNonEUnToken() {
        assertNull(windsurfAuth("""{"devin_session_token":true,"devin_auth1_token":"a","devin_account_id":"b",""" +
            """"devin_primary_org_id":"c"}"""))
        assertNull(windsurfAuth("""{"devin_session_token":"s","devin_auth1_token":false,"devin_account_id":"b",""" +
            """"devin_primary_org_id":"c"}"""))
        assertEquals("true", windsurfAuth("""{"devin_session_token":"true","devin_auth1_token":"a",""" +
            """"devin_account_id":"b","devin_primary_org_id":"c"}""")?.session)   // la stringa «true» resta un token
    }

    @Test
    fun xai_separatoriUgualiSulleDueApp() {
        assertEquals("team" to "chiave", xaiParts("team chiave"))
        assertEquals("team" to "chiave", xaiParts("team\nchiave"))
        assertEquals("team" to "chiave", xaiParts("team\u00A0chiave"))
        assertEquals("team" to "chiave", xaiParts("team\t \u00A0chiave"))
        assertNull(xaiParts("team\u2003chiave"))
        assertNull(xaiParts("team\u3000chiave"))
        assertNull(xaiParts("team\u001Cchiave"))
    }

    @Test
    fun deepseek_saldoConIlTrattinoBassoNonENumero() {
        assertTrue(runCatching {
            Parsers.deepseek("""{"balance_infos":[{"currency":"USD","total_balance":"1_000"}]}""")
        }.exceptionOrNull() is ApiException)
    }

    // --- Mod. 50: Copilot, avviso quando si supera il compreso dei crediti AI ------------------------------------

    private fun copilot(entitlement: Int, usati: Int): List<UsageWindow> {
        val f = listOf(File("../../fixtures"), File("../fixtures"), File("fixtures")).first { it.isDirectory }
        val testo = File(f, "copilot/user-credits.CopilotUsageModelsTests_swift.json").readText()
        val vecchio = Regex("\"premium_interactions\":\\s*\\{[^}]*\\}").find(testo)!!.value
        val nuovo = "\"premium_interactions\": {\"unlimited\": false, \"entitlement\": $entitlement, \"remaining\": 0, " +
            "\"percent_remaining\": 0.0, \"quota_id\": \"premium_interactions\", \"credits_used\": $usati}"
        return Parsers.copilot(testo.replace(vecchio, nuovo))
    }

    @Test
    fun copilotOverage_unAvvisoFinchéLaRigaResta() {
        val oltre = copilot(300, 420)
        assertTrue(oltre.any { it.key == "copilot:overage" })
        val (avvisi, notificati) = copilotOverageAlerts(oltre, emptySet())
        val a = avvisi.single()
        assertEquals("copilot:overage", a.key)
        assertEquals("Copilot: oltre i crediti compresi", a.title)
        assertFalse(a.critical)
        assertTrue(a.text.startsWith("120 crediti oltre i compresi"))
        assertTrue(a.text.endsWith(". Da qui l'uso in più si paga a parte, se hai un budget su GitHub."))
        assertEquals(setOf("copilot"), notificati)
        assertEquals(emptyList<Alert>() to setOf("copilot"), copilotOverageAlerts(oltre, notificati))
        val sotto = copilot(300, 100)
        assertFalse(sotto.any { it.key == "copilot:overage" })
        assertEquals(emptyList<Alert>() to emptySet<String>(), copilotOverageAlerts(sotto, notificati))
        assertEquals("copilot:overage", copilotOverageAlerts(oltre, emptySet()).first.single().key)
    }

    @Test
    fun copilotOverage_accountSeparatoDalPrincipale() {
        val principale = copilot(300, 420)
        val account = accountWindows(copilot(50, 80), ExtraAccount("copilot", 2, "Lavoro"))
        val (avvisi, notificati) = copilotOverageAlerts(principale + account, emptySet())
        assertEquals(listOf("copilot:overage" to "Copilot: oltre i crediti compresi",
            "copilot:@2:overage" to "Copilot · Lavoro: oltre i crediti compresi"), avvisi.map { it.key to it.title })
        assertTrue(avvisi[1].text.startsWith("30 crediti oltre i compresi"))
        assertEquals(setOf("copilot", "copilot:@2"), notificati)
        val (soloAccount, dopo) = copilotOverageAlerts(copilot(300, 100) + account, setOf("copilot"))
        assertEquals(listOf("copilot:@2:overage"), soloAccount.map { it.key })
        assertEquals(setOf("copilot:@2"), dopo)
        val altre = listOf(UsageWindow("cursor", "cursor:overage", "Uso aggiuntivo in corso", 0.0, null, null, note = "x"),
            UsageWindow("copilot", "copilot:credits_used", "Crediti AI", 0.0, null, null, note = "x"))
        assertEquals(emptyList<Alert>() to emptySet<String>(), copilotOverageAlerts(altre, emptySet()))
    }

    @Test
    fun saldiAvvisi_comprendeCopilot() {
        val src = sorgente("Saldi.kt")
        assertTrue(src.contains("copilotOverageAlerts(windows, "))
        assertTrue(src.contains("\"copilot_overage_notified\""))
    }

    // --- Revisione di B1, punto 1: l'avviso Copilot non torna dopo una lettura fallita -----------------------------

    @Test
    fun copilotOverage_letturaFallitaNonDimenticaGliAvvisati() {
        val oltre = copilot(300, 420)
        val notificati = copilotOverageAlerts(oltre, emptySet()).second
        val (avvisi, dopo) = copilotOverageAlerts(emptyList(), notificati)   // prima lettura fallita
        assertTrue(avvisi.isEmpty())
        assertEquals(setOf("copilot"), dopo)
        assertEquals(emptyList<Alert>() to setOf("copilot"), copilotOverageAlerts(oltre, dopo))
        val account = accountWindows(copilot(50, 80), ExtraAccount("copilot", 2, "Lavoro"))
        val entrambi = copilotOverageAlerts(oltre + account, emptySet()).second
        assertEquals(emptyList<Alert>() to setOf("copilot:@2"), copilotOverageAlerts(copilot(300, 100), entrambi))
    }

    @Test
    fun copilotOverage_rigaSparitaConAltreRigheSiRiattiva() {
        val sotto = copilot(300, 100)
        assertTrue(sotto.any { it.provider == "copilot" })
        assertEquals(emptyList<Alert>() to emptySet<String>(), copilotOverageAlerts(sotto, setOf("copilot")))
        assertEquals("copilot:overage", copilotOverageAlerts(copilot(300, 420), emptySet()).first.single().key)
    }

    /** Revisione di B1, punto 2: stessi casi di test_amp_mesi_nel_fuso_del_sistema_con_l_ora_legale su Windows. */
    @Test
    fun amp_mesiConLOraLegaleComeWindows() {
        val roma = ZoneId.of("Europe/Rome")
        val casi = listOf("2026-03-20T23:30:00Z" to "2026-04-20T22:30:00Z", "2026-10-20T23:30:00Z" to "2026-11-21T00:30:00Z",
            "2026-01-30T23:30:00Z" to "2026-02-27T23:30:00Z")
        for ((adesso, atteso) in casi) for (testo in listOf(
            "Amp Pro Tier: agent usage \$5 of \$10 remaining - resets upon renewal in 1 month",
            "Subscription Megawatt: 68% other usage and 97% orb usage remaining - resets upon renewal in 1 month")) {
            val (w) = ampWindows("Signed in as utente\n$testo", Instant.parse(adesso), roma)
            assertEquals(testo, Instant.parse(atteso), w.resetsAt)
        }
    }

    /** Revisione di B1, punto 3: stesso elenco di _DATE_COMUNI in test_revisione6_servizi.py (uscita in UTC). */
    @Test
    fun parseInstant_stessaGrammaticaDiWindows() {
        val casi = listOf(
            "2026-12-05T10:00:00" to "2026-12-05T10:00:00Z",
            "2026-12-05 10:00:00" to "2026-12-05T10:00:00Z",
            "2026-12-05" to "2026-12-05T00:00:00Z",
            "2026-12-05T10:00:00+02:00" to "2026-12-05T08:00:00Z",
            "2026-12-05T10:00:00Z" to "2026-12-05T10:00:00Z",
            "2026-12-05 10:00:00+00:00" to "2026-12-05T10:00:00Z",
            "2026-12-05 10:00:00Z" to "2026-12-05T10:00:00Z",
            "2026-12-05T10:00:00+0000" to "2026-12-05T10:00:00Z",
            "2026-12-05T10:00:00+01" to "2026-12-05T09:00:00Z",
            "2026-12-05T10:00:00-00:00" to "2026-12-05T10:00:00Z",
            "2026-12-05T10:00:00+18:00" to "2026-12-04T16:00:00Z",
            "2026-12-05Z" to "2026-12-05T00:00:00Z",
            "2026-12-05+01:00" to "2026-12-04T23:00:00Z",
            "2026-12-05T10:00Z" to "2026-12-05T10:00:00Z",
            "2026-12-05T10:00:00.5" to "2026-12-05T10:00:00.500Z",
            "2026-12-05T10:00:00.123456789Z" to "2026-12-05T10:00:00.123456Z",
            "2026-12-05T10:00:00.123456+00:00" to "2026-12-05T10:00:00.123456Z",
            " 2026-12-05T10:00:00Z " to "2026-12-05T10:00:00Z",
            "2026-12-05T10:00:00.1234567891Z" to null,
            "2026-12-05T10:00:00z" to null,
            "2026-12-05T10Z" to null,
            "2026-12-05T10:00:00,5Z" to null,
            "2026-12-05T10:00:00+01:00:30" to null,
            "2026-12-05T10:00:00+18:30" to null,
            "2026-12-05T10:00:00+19:00" to null,
            "2026-12-05 10:00:00 +01:00" to null,
            "2026-12-05T10:00:00+01:00[Europe/Rome]" to null,
            "2026-12-05T24:00:00" to null,
            "2026-12-05T10:00:60Z" to null,
            "2026-02-30" to null,
            "0000-01-01T00:00:00Z" to null,
            "20261205" to null,
            "20261205T100000Z" to null,
            "2026-W49-1" to null,
            "２０２６-12-05" to null,
            "ieri" to null,
        )
        for ((testo, atteso) in casi) assertEquals(testo, atteso?.let { Instant.parse(it) }, parseInstant(testo))
    }

    // --- Revisione di B1, punto 4: Windsurf «Accedi» con la sessione già salvata avvisa una volta -----------------

    /** Simula i tentativi di LoginActivity: (url, stessa sessione) → quali mostrano il Toast. */
    private fun tentativi(vararg t: Pair<String, Boolean>): List<Boolean> {
        var n = 0
        var totale = 0
        var ultimo: String? = null
        var avvisato = false
        return t.map { (url, same) ->
            val passo = windsurfSameSessionStep(n, totale, ultimo, url, same, avvisato)
            n = passo.count; totale = passo.total; ultimo = url
            if (passo.warn) avvisato = true
            passo.warn
        }
    }

    @Test
    fun windsurfSameSessionStep_avvisaUnaVoltaAlTerzoTentativoSullaStessaPagina() {
        val a = "https://windsurf.com/profile"
        assertEquals(listOf(false, false, true, false, false, false), tentativi(*Array(6) { a to true }))
        // catena di redirect: ogni pagina nuova azzera il contatore
        val b = "https://windsurf.com/login"
        assertEquals(listOf(false, false, false, false, true),
            tentativi("https://windsurf.com" to true, b to true, a to true, a to true, a to true))
        // pagina ancora vuota: non conta, ma non azzera sulla stessa pagina
        assertEquals(listOf(false, false, false, true), tentativi(a to true, a to false, a to true, a to true))
        // già avvisato: mai più, neanche su un'altra pagina
        assertEquals(WindsurfSameStep(0, 4, false), windsurfSameSessionStep(5, 4, a, b, false, true))
        assertEquals(WindsurfSameStep(3, 3, false), windsurfSameSessionStep(2, 2, a, a, true, true))
        assertEquals(WindsurfSameStep(1, 2, false), windsurfSameSessionStep(7, 1, a, b, true, false))
    }

    @Test
    fun windsurfSameSessionStep_urlCheCambiaSempreAvvisaUnaVoltaSola() {
        // Terza revisione di B1: la query (o il frammento) cambia a ogni lettura → stessa pagina, avviso al terzo.
        val query = tentativi(*Array(8) { "https://windsurf.com/profile?t=$it" to true })
        assertEquals(listOf(false, false, true, false, false, false, false, false), query)
        val frammento = tentativi(*Array(8) { "https://windsurf.com/profile#s$it" to true })
        assertEquals(1, frammento.count { it })
        // Rimbalzo /a ↔ /b: il contatore della pagina riparte sempre, ma al sesto tentativo in tutto si avvisa.
        val rimbalzo = tentativi(*Array(8) { (if (it % 2 == 0) "https://windsurf.com/a" else "https://windsurf.com/b") to true })
        assertEquals(listOf(false, false, false, false, false, true, false, false), rimbalzo)
        // Le pagine vuote non contano neanche nel totale.
        val conVuote = tentativi(*Array(12) { (if (it % 2 == 0) "https://windsurf.com/a" else "https://windsurf.com/b") to (it % 4 < 2) })
        assertEquals(1, conVuote.count { it })
        assertEquals(9, conVuote.indexOf(true))   // pieni agli indici 0, 1, 4, 5, 8, 9: il sesto è il 9
    }

    @Test
    fun windsurfSamePage_soloHostEPercorso() {
        assertTrue(windsurfSamePage("https://windsurf.com/profile?t=1", "https://windsurf.com/profile?t=2#x"))
        assertTrue(windsurfSamePage("https://Windsurf.com./profile/", "http://windsurf.com/profile"))
        assertFalse(windsurfSamePage("https://windsurf.com/a", "https://windsurf.com/b"))
        assertFalse(windsurfSamePage("https://windsurf.com/a", "https://app.devin.ai/a"))
        assertTrue(windsurfSamePage(null, null))
        assertFalse(windsurfSamePage(null, "https://windsurf.com/a"))
        assertTrue(windsurfSamePage("non un url ^", "non un url ^?x"))   // non analizzabile: senza query e frammento
        assertEquals(6, WINDSURF_SAME_MAX_TOTAL)
    }

    @Test
    fun loginActivity_avvisaSeELaSessioneGiaSalvata() {
        val src = sorgente("LoginActivity.kt")
        assertTrue(src.contains("windsurfSameSessionStep(windsurfSame, windsurfTotale, windsurfUltimaPagina, view.url,"))
        assertTrue(src.contains("windsurfTotale = passo.total"))
        assertTrue(src.contains("È la sessione già salvata: se è scaduta esci da Windsurf e rientra"))
    }

    // --- Seconda revisione di B1, punto 1: account tolto o Copilot spento escono dai già avvisati ---------------

    @Test
    fun copilotOverage_accountToltoERiaggiuntoAvvisaDiNuovo() {
        val principale = copilot(300, 420)
        val account = accountWindows(copilot(50, 80), ExtraAccount("copilot", 2, "Lavoro"))
        val notificati = copilotOverageAlerts(principale + account, emptySet(), setOf("copilot", "copilot:@2")).second
        assertEquals(setOf("copilot", "copilot:@2"), notificati)
        val dopo = copilotOverageAlerts(principale, notificati, setOf("copilot")).second
        assertEquals(setOf("copilot"), dopo)
        val nuovo = accountWindows(copilot(40, 90), ExtraAccount("copilot", 2, "Casa"))
        val avvisi = copilotOverageAlerts(principale + nuovo, dopo, setOf("copilot", "copilot:@2")).first
        assertEquals(listOf("copilot:@2:overage" to "Copilot · Casa: oltre i crediti compresi"), avvisi.map { it.key to it.title })
    }

    @Test
    fun copilotOverage_servizioSpentoERiaccesoAvvisaDiNuovo() {
        val oltre = copilot(300, 420)
        val notificati = copilotOverageAlerts(oltre, emptySet(), setOf("copilot")).second
        assertEquals(emptyList<Alert>() to emptySet<String>(), copilotOverageAlerts(emptyList(), notificati, emptySet()))
        assertEquals("copilot:overage", copilotOverageAlerts(oltre, emptySet(), setOf("copilot")).first.single().key)
        assertEquals(emptyList<Alert>() to setOf("copilot"), copilotOverageAlerts(emptyList(), notificati, setOf("copilot")))
    }

    @Test
    fun saldiAvvisi_passaIProprietariCopilotAttivi() {
        val src = sorgente("Saldi.kt")
        assertTrue(src.contains("copilotOverageAlerts(windows, copilotNotified, attivi)"))
        assertTrue(src.contains("store.hasCredential(accountId(it.service, it.n))"))
    }

    // --- Terza revisione di B1 (integrazione), problema 1: «Togli» toglie subito l'account dai già avvisati ----------

    @Test
    fun copilotOverage_toltoERiaggiuntoSenzaControlloInMezzo() {
        // «Togli» Lavoro e subito «Aggiungi account» Casa (n = 2) senza un controllo in mezzo: lo scenario della revisione.
        val p = copilot(300, 420)
        val lavoro = accountWindows(copilot(50, 80), ExtraAccount("copilot", 2, "Lavoro"))
        val n1 = copilotOverageAlerts(p + lavoro, emptySet(), setOf("copilot", "copilot:@2")).second
        assertEquals(setOf("copilot", "copilot:@2"), n1)
        // UsageChecker.forgetAccount (dentro il mutex): setCopilotNotified(copilotNotified - id)
        val dopoTogli = n1 - "copilot:@2"
        val casa = accountWindows(copilot(40, 90), ExtraAccount("copilot", 2, "Casa"))
        val (avvisi, n2) = copilotOverageAlerts(p + casa, dopoTogli, setOf("copilot", "copilot:@2"))
        assertEquals(listOf("copilot:@2:overage" to "Copilot · Casa: oltre i crediti compresi"), avvisi.map { it.key to it.title })
        assertEquals(setOf("copilot", "copilot:@2"), n2)
        // Senza togliere l'id (com'era): nessun avviso per Casa.
        assertEquals(emptyList<Alert>(), copilotOverageAlerts(p + casa, n1, setOf("copilot", "copilot:@2")).first)
    }

    @Test
    fun forgetAccount_togliLAccountDaiGiaAvvisatiDiCopilot() {
        val src = sorgente("UsageWorker.kt")
        val i = src.indexOf("fun forgetAccount(context: Context, id: String)")
        val corpo = src.substring(i, src.indexOf("\n    }\n", i))
        val mutex = corpo.substring(corpo.indexOf("mutex.withLock {"))
        assertTrue(mutex.contains("SaldiPrefs.setCopilotNotified(app, SaldiPrefs.copilotNotified(app) - id)"))
        // dentro il blocco del mutex, prima che si chiuda
        assertTrue(mutex.indexOf("SaldiPrefs.setCopilotNotified") < mutex.indexOf("\n            }"))
    }
}
