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

    @Test fun clientIdIsNotInvented() {
        assertEquals("", COPILOT_CLIENT_ID)   // finché l'utente non registra l'OAuth App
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
}
