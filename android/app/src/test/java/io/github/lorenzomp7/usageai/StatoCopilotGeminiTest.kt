package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * Stato dei servizi (mod. 8), accesso a Copilot con il codice di GitHub (mod. 11) e Gemini letto dalla pagina
 * dei consumi (mod. 42). Mod. 8 e 11: stessi casi di windows/tests/test_stato_copilot.py.
 */
class StatoCopilotGeminiTest {
    private val now: Instant = Instant.parse("2026-11-30T12:00:00Z")

    /** I test girano in android/app: le fixture stanno nella cartella fixtures/ della repo. */
    private fun fx(path: String): String =
        listOf(File("../../fixtures/$path"), File("../fixtures/$path"), File("fixtures/$path")).first { it.exists() }.readText()

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return
            throw AssertionError("Attesa ${T::class.simpleName}, arrivata ${e.javaClass.simpleName}: ${e.message}")
        }
        throw AssertionError("Attesa ${T::class.simpleName}, nessuna eccezione")
    }

    // ---------------- Mod. 8: letture ----------------

    @Test fun statuspageLevels() {
        val expected = mapOf(
            "none" to StatusLevel.NONE, "minor" to StatusLevel.MINOR, "major" to StatusLevel.MAJOR,
            "critical" to StatusLevel.MAJOR, "maintenance" to StatusLevel.MINOR,
        )
        for ((name, level) in expected) assertEquals(name, level, parseStatuspage(fx("status/statuspage-$name.json")).first)
    }

    @Test fun statuspageDescriptionUnknownAndBroken() {
        assertEquals(StatusLevel.MINOR to "Minor Service Outage", parseStatuspage(fx("status/statuspage-minor.json")))
        assertEquals(StatusLevel.UNKNOWN to "", parseStatuspage("""{"status":{"indicator":"boh"}}"""))
        assertThrows<ApiException> { parseStatuspage("<html>") }
        assertThrows<ApiException> { parseStatuspage("""{"page":{}}""") }
    }

    private fun incidents(vararg ids: String): String {
        val all = Json.parseToJsonElement(fx("status/google-incidents.json")) as JsonArray
        return JsonArray(all.filter { ((it as JsonObject)["id"] as JsonPrimitive).content in ids }).toString()
    }

    @Test fun googleIncidents() {
        assertEquals(StatusLevel.MAJOR to "Gemini is unavailable for many users.",
            parseGoogleIncidents(fx("status/google-incidents.json"), now))
        assertEquals(StatusLevel.MINOR to "Some users are experiencing slow responses in Gemini.",
            parseGoogleIncidents(incidents("esempio-gemini-lieve"), now))
        assertEquals(StatusLevel.MAJOR, parseGoogleIncidents(incidents("esempio-gemini-grave"), now).first)
        assertEquals(StatusLevel.NONE to "", parseGoogleIncidents(incidents("esempio-gemini-risolto"), now))
        assertEquals(StatusLevel.NONE to "", parseGoogleIncidents(incidents("esempio-altro-prodotto"), now))
        assertThrows<ApiException> { parseGoogleIncidents("{}", now) }
    }

    @Test fun googleIncidentFutureEndAndLongText() {
        val desc = "\\n" + "a".repeat(200) + "\\nseconda riga"
        val json = """[{"end":"${now.plus(Duration.ofHours(1))}","severity":"medium","status_impact":"SERVICE_INFORMATION",
            "service_name":"Altro","affected_products":[{"title":"Gemini","id":"x"}],"external_desc":"$desc"}]"""
        val (level, text) = parseGoogleIncidents(json, now)
        assertEquals(StatusLevel.MINOR, level)
        assertEquals(120, text.length)
        assertTrue(text.endsWith("…"))
    }

    // ---------------- Mod. 8: stato nel tempo ----------------

    private fun st(level: StatusLevel, at: Instant = now, since: Instant? = null) =
        ServiceStatus(level, "Partial System Outage", "https://status.claude.com", at.toEpochMilli(), since?.toEpochMilli())

    @Test fun shouldAlert() {
        val major = st(StatusLevel.MAJOR)
        assertTrue(shouldAlertStatus(st(StatusLevel.NONE), major))
        assertTrue(shouldAlertStatus(null, major))
        assertFalse(shouldAlertStatus(st(StatusLevel.MAJOR), major))
        assertTrue(shouldAlertStatus(st(StatusLevel.MINOR), major))
        assertFalse(shouldAlertStatus(null, st(StatusLevel.MINOR)))
    }

    @Test fun sinceIsKeptUntilNone() {
        val start = now.minus(Duration.ofMinutes(30))
        val old = st(StatusLevel.MINOR, since = start)
        assertEquals(start.toEpochMilli(), nextStatus(old, StatusLevel.MAJOR, "x", "p", now).since)
        assertEquals(now.toEpochMilli(), nextStatus(null, StatusLevel.MAJOR, "x", "p", now).since)
        assertNull(nextStatus(old, StatusLevel.NONE, "", "p", now).since)
    }

    @Test fun staleAfter60Minutes() {
        val s = st(StatusLevel.MAJOR)
        assertEquals(StatusLevel.MAJOR, staleStatus(s, now.plus(Duration.ofMinutes(59))).level)
        assertEquals(StatusLevel.UNKNOWN, staleStatus(s, now.plus(Duration.ofMinutes(61))).level)
    }

    @Test fun googleDueEvery30Minutes() {
        assertTrue(googleDue(0L, now))
        assertFalse(googleDue(now.minus(Duration.ofMinutes(29)).toEpochMilli(), now))
        assertTrue(googleDue(now.minus(Duration.ofMinutes(31)).toEpochMilli(), now))
    }

    @Test fun statusLineTextsAndColors() {
        assertEquals("● Problemi lievi in corso: Partial System Outage", statusLine(st(StatusLevel.MINOR)))
        assertEquals("● Disservizio in corso: Partial System Outage", statusLine(st(StatusLevel.MAJOR)))
        assertNull(statusLine(st(StatusLevel.NONE)))
        assertNull(statusLine(st(StatusLevel.UNKNOWN)))
        assertNull(statusLine(null))
        assertEquals(0xFFE6B800.toInt(), statusColor(StatusLevel.MINOR))
        assertEquals(0xFFD2322D.toInt(), statusColor(StatusLevel.MAJOR))
        assertNull(statusColor(StatusLevel.NONE))
    }

    @Test fun statusesJsonRoundtrip() {
        val m = mapOf("claude" to st(StatusLevel.MAJOR, since = now.minus(Duration.ofMinutes(5))), "codex" to st(StatusLevel.NONE))
        assertEquals(m, statusesFromJson(statusesToJson(m)))
        assertEquals(emptyMap<String, ServiceStatus>(), statusesFromJson("""{"x":{"level":"BOH"},"y":3}"""))
        assertEquals(emptyMap<String, ServiceStatus>(), statusesFromJson("non json"))
        assertEquals(emptyMap<String, ServiceStatus>(), statusesFromJson(null))
    }

    @Test fun statusSourcesCoverTheFiveServices() {
        assertEquals(listOf("claude", "codex", "cursor", "copilot", "gemini"), STATUS_SOURCES.map { it.provider })
        assertTrue(STATUS_SOURCES.all { it.apiUrl.startsWith("https://") && it.pageUrl.startsWith("https://") })
        assertEquals(listOf("gemini"), STATUS_SOURCES.filter { it.google }.map { it.provider })
    }

    // ---------------- Mod. 11: Copilot con il codice di GitHub ----------------

    private val device = """{"device_code":"codice-dispositivo-finto","user_code":"WDJB-MJHT",""" +
        """"verification_uri":"https://github.com/login/device","expires_in":900,"interval":5}"""

    @Test fun clientIdIsTheRegisteredOAuthApp() {
        assertEquals("Ov23ct4SAz6ANexXR76Q", COPILOT_CLIENT_ID)   // OAuth App «UsageAI» registrata da Lorenzo (01/12/2026)
    }

    @Test fun deviceCodeValidAndChecks() {
        assertEquals(GithubDeviceCode("codice-dispositivo-finto", "WDJB-MJHT", "https://github.com/login/device", 5, 900),
            githubDeviceCode(device))
        for (uri in listOf("http://github.com/login/device", "https://evil.example.com/login/device", "https://github.com.evil.io/x"))
            assertThrows<ApiException> { githubDeviceCode(device.replace("https://github.com/login/device", uri)) }
        assertThrows<ApiException> { githubDeviceCode(device.replace("WDJB-MJHT", "wdjb mjht")) }
        val fast = githubDeviceCode(device.replace("\"interval\":5", "\"interval\":0").replace("900", "10"))
        assertEquals(1L, fast.interval)
        assertEquals(60L, fast.expiresIn)
        assertEquals(30L, githubDeviceCode(device.replace("\"interval\":5", "\"interval\":99")).interval)
        try {
            githubDeviceCode("""{"error":"device_flow_disabled"}""")
            throw AssertionError("attesa ApiException")
        } catch (e: ApiException) {
            assertEquals("L'accesso con codice non è attivo per l'app UsageAI su GitHub.", e.message)
        }
    }

    @Test fun githubPollCases() {
        val cases = listOf(
            """{"access_token":"gho_finto123","token_type":"bearer","scope":"read:user"}""" to GithubPoll.Token("gho_finto123"),
            """{"error":"authorization_pending"}""" to GithubPoll.Pending,
            """{"error":"slow_down","interval":10}""" to GithubPoll.SlowDown,
            """{"error":"expired_token"}""" to GithubPoll.Failed("Il codice è scaduto: riprova."),
            """{"error":"token_expired"}""" to GithubPoll.Failed("Il codice è scaduto: riprova."),
            """{"error":"access_denied"}""" to GithubPoll.Failed("Accesso negato su GitHub."),
            """{"error":"device_flow_disabled"}""" to GithubPoll.Failed("L'accesso con codice non è attivo per l'app UsageAI su GitHub."),
            """{"error":"incorrect_client_credentials"}""" to GithubPoll.Failed("Identificativo dell'app GitHub non valido: aggiorna UsageAI."),
            """{"error":"incorrect_device_code"}""" to GithubPoll.Failed("Accesso a GitHub non riuscito (incorrect_device_code)."),
            "non json" to GithubPoll.Failed("Risposta di GitHub non leggibile."),
            """{"access_token":"gho_x\r\nX-Altro: 1"}""" to GithubPoll.Failed("Risposta di GitHub non leggibile."),
        )
        for ((body, expected) in cases) assertEquals(body, expected, githubPoll(body))
    }

    // ---------------- Mod. 42: Gemini dalla pagina dei consumi ----------------

    private val rome: java.time.ZoneId = java.time.ZoneId.of("Europe/Rome")   // now = lunedì 13:00 a Roma

    private fun at(s: String): Instant = Instant.parse(s)

    @Test fun pageFixtureGivesTwoWindowsAndSource() {
        val ws = parseGeminiPage(fx("gemini/usage-page.costruita.txt"), now, rome)
        assertEquals(listOf("gemini:gxu_five_hourly", "gemini:gxu_weekly", "gemini:source"), ws.map { it.key })
        assertEquals(listOf("Sessione 5 ore", "Settimana", "Fonte"), ws.map { it.label })
        assertEquals(45.0, ws[0].utilization, 1e-9)
        assertEquals(at("2026-11-30T15:20:00Z"), ws[0].resetsAt)
        assertEquals(Duration.ofHours(5), ws[0].length)
        assertEquals(30.0, ws[1].utilization, 1e-9)
        assertEquals(at("2026-12-07T08:00:00Z"), ws[1].resetsAt)   // lunedì 9:00 è già passato: lunedì prossimo
        assertEquals(Duration.ofDays(7), ws[1].length)
        assertEquals("letto dalla pagina", ws[2].note)
        assertTrue(ws[2].isInfo)
    }

    @Test fun pageLeftVariantsAndErrors() {
        assertEquals(45.0, parseGeminiPage("Current usage\n55% left\nResets in 1 hour", now, rome)[0].utilization, 1e-9)
        assertEquals(45.0, parseGeminiPage("Current usage\n55%\nremaining", now, rome)[0].utilization, 1e-9)
        val it = parseGeminiPage("Utilizzo attuale\n70,5% disponibile\nSi azzera tra 2 ore", now, rome)[0]
        assertEquals(29.5, it.utilization, 1e-9)
        assertEquals(at("2026-11-30T14:00:00Z"), it.resetsAt)
        val weeklyOnly = parseGeminiPage("Weekly limit\n12% used", now, rome)
        assertEquals(listOf("gemini:gxu_weekly", "gemini:source"), weeklyOnly.map { it.key })
        assertNull(weeklyOnly[0].resetsAt)
        assertThrows<ApiException> { parseGeminiPage("Current usage\nUnlimited", now, rome) }
        assertThrows<ApiException> { parseGeminiPage("Sign in", now, rome) }
    }

    @Test fun resetFormats() {
        val cases = mapOf(
            "Resets in 3 hours 20 minutes" to "2026-11-30T15:20:00Z",
            "Si azzera tra 3 ore e 20 minuti" to "2026-11-30T15:20:00Z",
            "Resets in 45 min" to "2026-11-30T12:45:00Z",
            "Resets in 2 days" to "2026-12-02T12:00:00Z",
            "Resets at 3:45 PM" to "2026-11-30T14:45:00Z",
            "Si azzera alle 15:45" to "2026-11-30T14:45:00Z",
            "Resets at 9:00 AM" to "2026-12-01T08:00:00Z",
            "Resets at 12:30 AM" to "2026-11-30T23:30:00Z",
            "Si azzera lunedì alle 9:00" to "2026-12-07T08:00:00Z",
            "Resets on Wednesday at 9:00 AM" to "2026-12-02T08:00:00Z",
            "Resets tomorrow at 9:00 AM" to "2026-12-01T08:00:00Z",
            "Si azzera domani alle 9" to "2026-12-01T08:00:00Z",
        )
        for ((text, expected) in cases) assertEquals(text, at(expected), parseGeminiReset(text, now, rome))
        assertNull(parseGeminiReset("Resets Dec 7 at 9:00 AM", now, rome))   // con la data: meglio niente che sbagliato
        assertNull(parseGeminiReset("Resets 7/12 at 9:00", now, rome))
        assertNull(parseGeminiReset("Resets soon", now, rome))
    }

    @Test fun pageReadyLoginAndFallback() {
        assertTrue(geminiPageReady(fx("gemini/usage-page.costruita.txt")))
        assertFalse(geminiPageReady("Loading…"))
        assertFalse(geminiPageReady("Current usage"))   // titolo senza numeri: la pagina non ha finito
        assertTrue(geminiPageNeedsLogin("https://accounts.google.com/v3/signin/identifier?continue=https%3A%2F%2Fgemini.google.com"))
        assertFalse(geminiPageNeedsLogin("https://gemini.google.com/usage?hl=en"))
        assertFalse(geminiPageNeedsLogin("non un indirizzo"))
        assertTrue(geminiPageFallbackWanted(404, false))   // firma rifiutata
        assertTrue(geminiPageFallbackWanted(400, false))
        assertTrue(geminiPageFallbackWanted(0, true))      // risposta arrivata ma formato non riconosciuto
        assertFalse(geminiPageFallbackWanted(0, false))    // rete o account senza limiti
        assertFalse(geminiPageFallbackWanted(429, false))
        assertFalse(geminiPageFallbackWanted(503, false))
    }

    // ---------------- Correzioni della revisione (mod. 8, 11 e 42) ----------------

    private fun geminiError(body: String): ApiException =
        try { Parsers.gemini(body); throw AssertionError("attesa ApiException") } catch (e: ApiException) { e }

    /** La riserva parte per un formato cambiato, non per «Questo account Google non riporta limiti…». */
    @Test fun pageFallbackOnlyForChangedFormat() {
        val noLimits = geminiError("""[{"data":{"viewer":{"rpcs":{"getUsageInfo":{"pools":[]}}}}}]""")
        assertTrue(noLimits.message!!.startsWith("Questo account Google non riporta limiti"))
        assertFalse(noLimits.formatChanged)
        assertFalse(geminiPageFallbackWanted(noLimits.status, noLimits.formatChanged))
        for (body in listOf("non json", """{"altro":1}""", """[{"data":{"viewer":{"rpcs":{}}}}]""")) {
            val e = geminiError(body)
            assertTrue(body, e.formatChanged)
            assertTrue(body, geminiPageFallbackWanted(e.status, e.formatChanged))
        }
    }

    @Test fun pageRetryNotBeforeOneHour() {
        val t = now.toEpochMilli()
        assertTrue(geminiPageAttemptDue(0L, t))                                  // mai fallita
        assertFalse(geminiPageAttemptDue(t - 59 * 60_000L, t))                   // fallita 59 minuti fa
        assertTrue(geminiPageAttemptDue(t - 60 * 60_000L, t))                    // un'ora dopo: si riprova
        assertTrue(geminiPageAttemptDue(t + 5 * 60_000L, t))                     // orologio tornato indietro
    }

    /** consent.google.com (o altro) non è la pagina dei consumi: resta l'errore della query. */
    @Test fun pageElsewhereKeepsQueryError() {
        assertTrue(geminiPageElsewhere("https://consent.google.com/ml?continue=https://gemini.google.com/usage"))
        assertTrue(geminiPageElsewhere("non un indirizzo"))
        assertFalse(geminiPageElsewhere("https://gemini.google.com/usage?hl=en"))
        assertFalse(geminiPageElsewhere("https://accounts.google.com/v3/signin/identifier"))   // accesso: AuthException
    }

    /** Dopo più di 60 minuti senza controlli (Doze) lo stesso disservizio non si notifica di nuovo. */
    @Test fun statusAlertComparesWithSavedLevelWithoutExpiry() {
        val t = now.toEpochMilli()
        val saved = ServiceStatus(StatusLevel.MAJOR, "Giù", "https://status.claude.com", t - 2 * 3_600_000L, t - 3 * 3_600_000L)
        assertEquals(StatusLevel.UNKNOWN, staleStatus(saved, now).level)   // per la schermata è vecchio…
        val (next, alert) = applyStatusRead(saved, StatusLevel.MAJOR, "Ancora giù", saved.page, now)
        assertFalse(alert)                                                   // …ma non per la notifica
        assertEquals(saved.since, next.since)
        val minor = saved.copy(level = StatusLevel.MINOR)
        assertTrue(applyStatusRead(minor, StatusLevel.MAJOR, "Giù", saved.page, now).second)
        assertTrue(applyStatusRead(null, StatusLevel.MAJOR, "", saved.page, now).second)
        assertFalse(applyStatusRead(saved, StatusLevel.NONE, "", saved.page, now).second)
    }

    /** Il widget si ridisegna solo se pallini o righe cambiano, non per la sola ora della lettura. */
    @Test fun statusesVisiblyChangedIgnoresReadTime() {
        val t = now.toEpochMilli()
        val a = ServiceStatus(StatusLevel.MINOR, "Lento", "p", t - 60_000L, t - 60_000L)
        assertFalse(statusesVisiblyChanged(mapOf("claude" to a), mapOf("claude" to a.copy(checkedAt = t)), now))
        assertTrue(statusesVisiblyChanged(mapOf("claude" to a), mapOf("claude" to a.copy(level = StatusLevel.MAJOR)), now))
        assertTrue(statusesVisiblyChanged(emptyMap(), mapOf("claude" to a), now))
        val old = a.copy(checkedAt = t - 2 * 3_600_000L)   // vecchio: non mostrato; la lettura nuova lo rimostra
        assertTrue(statusesVisiblyChanged(mapOf("claude" to old), mapOf("claude" to a.copy(checkedAt = t)), now))
    }

    @Test fun githubHttpErrorTexts() {
        assertEquals("Accesso a GitHub non riuscito (HTTP 404).", githubHttpError(404, "<html>Not Found</html>"))
        assertEquals("Accesso a GitHub non riuscito (HTTP 422).", githubHttpError(422, ""))
        assertNull(githubHttpError(400, """{"error":"incorrect_device_code"}"""))   // errore in JSON: si legge
        assertEquals("Accesso a GitHub non riuscito (HTTP 429).", githubHttpError(429, """{"error":"x"}"""))
        assertEquals("Accesso a GitHub non riuscito (HTTP 502).", githubHttpError(502, ""))
        assertNull(githubHttpError(200, "non json"))
    }

    /** Specifica: «query non valida → stessi valori dalla pagina». Stessi valori nella risposta GraphQL e nel testo. */
    @Test fun pageGivesSameValuesAsQuery() {
        val graphql = """[{"data":{"viewer":{"rpcs":{"getUsageInfo":{"pools":[""" +
            """{"poolType":"GXU_FIVE_HOURLY","percentageUsed":0.45,"gxu":{"windowRefreshesAt":"2026-11-30T15:20:00Z"}},""" +
            """{"poolType":"GXU_WEEKLY","percentageUsed":0.3,"gxu":{"windowRefreshesAt":"2026-12-07T08:00:00Z"}}""" +
            """]}}}}}]"""
        val fromQuery = Parsers.gemini(graphql)
        val fromPage = parseGeminiPage(fx("gemini/usage-page.costruita.txt"), now, rome).filter { !it.isInfo }
        assertEquals(fromQuery.map { it.key }, fromPage.map { it.key })
        assertEquals(fromQuery.map { it.label }, fromPage.map { it.label })
        assertEquals(fromQuery.map { it.length }, fromPage.map { it.length })
        assertEquals(fromQuery.map { it.resetsAt }, fromPage.map { it.resetsAt })
        fromQuery.zip(fromPage).forEach { (q, pg) -> assertEquals(q.utilization, pg.utilization, 1e-9) }
    }

    /** Quando l'utente fornisce il testo vero (fixtures/gemini/registrate/usage-page.txt) deve leggersi. */
    @Test fun recordedPageIsReadable() {
        val f = listOf(File("../../fixtures/gemini/registrate/usage-page.txt"), File("../fixtures/gemini/registrate/usage-page.txt"))
            .firstOrNull { it.exists() } ?: return
        assertTrue(parseGeminiPage(f.readText(), now, rome).any { !it.isInfo })
    }
}
