package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Mod. 41: registro diagnostico senza segreti. Stessi casi di windows/tests/test_icona_diagnosi.py. */
class DiagnosiTest {
    // (testo vero, testo atteso nel registro)
    private val vectors = listOf(
        "token eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcDEF123_-x fine" to "token <rimosso> fine",
        """{"error":"invalid sk-ant-sid01-ABCDEFGHIJKLMNOPQRSTUV"}""" to """{"error":"invalid <rimosso>"}""",
        "Authorization: Bearer abc.def-123" to "Authorization: <rimosso>",
        """{"detail":"use Bearer abcdef123456 please"}""" to """{"detail":"use Bearer <rimosso> please"}""",
        "Cookie: sessionKey=abc123; lastActiveOrg=3f2504e0-4f89-41d3-9a0c-0305e82c3301" to "Cookie: <rimosso>",
        "sessionKey=abcDEF123456; theme=dark" to "sessionKey=<rimosso>; theme=dark",
        """{"access_token":"ya29.a0AfH6SMB","expires_in":3599}""" to """{"access_token":"<rimosso>","expires_in":3599}""",
        """{"msg":"logged as mario.rossi@gmail.com"}""" to """{"msg":"logged as utente@example.com"}""",
        """{"email":"mario.rossi@gmail.com"}""" to """{"email":"<rimosso>"}""",
        "org 3f2504e0-4f89-41d3-9a0c-0305e82c3301 ok" to "org <id> ok",
        """{"name":"Lorenzo","limit_name":"Fable","utilization":42.5}""" to
            """{"name":"<id>","limit_name":"Fable","utilization":42.5}""",
        """{"user_id":123456789,"used":12}""" to """{"user_id":<id>,"used":12}""",
        """[\"display_name\":\"Mario Rossi\",\"percent\":40]""" to """[\"display_name\":\"<id>\",\"percent\":40]""",
        "__Secure-next-auth.session-token=abc123def; path=/" to "__Secure-next-auth.session-token=<rimosso>; path=/",
        "see https://claude.ai/login?code=SECRET123&state=x now" to "see https://claude.ai/login?<rimosso> now",
        "pat ghp_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123 end" to "pat <rimosso> end",
        "x Q2xhdWRlQ29kZVNlc3Npb25Ub2tlbjEyMzQ1Njc4OTBhYmNkZWY y" to "x <rimosso> y",
        """{"device_code":"GmRhmhcxhwAzkoEqiMEg_DnyEysNkuNhszIySk9eS","user_code":"WDJB-MJHT","interval":5}""" to
            """{"device_code":"<rimosso>","user_code":"<rimosso>","interval":5}""",
        "ory_session_abcdefgh=MTY5ODc2; csrf_token=1" to "ory_session_abcdefgh=<rimosso>; csrf_token=<rimosso>",
        "WorkosCursorSessionToken=user_01ABC%3A%3Axyz" to "WorkosCursorSessionToken=<rimosso>",
        """{"phone":393331234567,"total_tokens":5000}""" to """{"phone":<rimosso>,"total_tokens":5000}""",
        "sk-or-v1-abcdef and sk-proj1234567890abcdefghij and xai-ABCDEFGHIJKLMNOPQRSTUVWX" to
            "<rimosso> and <rimosso> and <rimosso>",
        "key sk-proj-AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_abcdefghij end" to "key <rimosso> end",
        """{"login":"mario-rossi","analytics_tracking_id":"0123456789abcdef0123456789abcdef","chat_enabled":true}""" to
            """{"login":"<id>","analytics_tracking_id":"<id>","chat_enabled":true}""",
        """{"headers":{"x-api-key":"abc123","Cookie":"sessionKey=x"}}""" to
            """{"headers":{"x-api-key":"<rimosso>","Cookie":"<rimosso>"}}""",
        "set-cookie: __Host-session=abc; Path=/\nok" to "set-cookie: <rimosso>\nok",
    )

    @Test fun masksSecretsAndPersonalData() {
        for ((raw, expected) in vectors) assertEquals(raw, expected, maskSecrets(raw))
    }

    @Test fun serviceFromHostIncludingSubdomains() {
        assertEquals("claude", serviceOfUrl("https://claude.ai/api/organizations"))
        assertEquals("codex", serviceOfUrl("https://chatgpt.com/backend-api/wham/usage"))
        assertEquals("codex", serviceOfUrl("https://auth.openai.com/oauth/token"))
        assertEquals("gemini", serviceOfUrl("https://gemini.google.com/_/BardChatUi/data/batchexecute"))
        assertEquals("cursor", serviceOfUrl("https://www.cursor.com/api/usage-summary"))
        assertEquals("copilot", serviceOfUrl("https://user:pw@api.github.com:443/copilot_internal/user"))
        assertEquals("copilot", serviceOfUrl("https://github.com/login/device/code"))
        assertEquals("perplexity", serviceOfUrl("https://www.perplexity.ai/rest/billing/credits"))
        assertEquals("grok", serviceOfUrl("https://cli-chat-proxy.grok.com/v1/billing"))
        assertEquals("grok", serviceOfUrl("https://api.x.ai/v1/x"))
        assertEquals("mistral", serviceOfUrl("https://admin.mistral.ai/subscription"))
        assertEquals("openrouter", serviceOfUrl("https://openrouter.ai/api/v1/key"))
        assertEquals("kimi", serviceOfUrl("https://api.kimi.com/coding/v1/usages"))
        assertEquals("kimi", serviceOfUrl("https://api.moonshot.cn/v1/x"))
        assertEquals("aggiornamenti",
            serviceOfUrl("https://github.com/lorenzomp7/UsageAI/releases/download/ultima-build/update-android.json"))
        assertEquals("example.org", serviceOfUrl("https://Example.org/a"))
        assertEquals("sconosciuto", serviceOfUrl("nonsense"))
    }

    @Test fun maskedPathDropsQueryAndIds() {
        assertEquals("claude.ai/api/organizations/<id>/usage",
            maskedPath("https://claude.ai/api/organizations/3f2504e0-4f89-41d3-9a0c-0305e82c3301/usage?x=1#f"))
        assertEquals("api.github.com/copilot_internal/user", maskedPath("https://user:pw@api.github.com:443/copilot_internal/user"))
        assertEquals("www.perplexity.ai/rest/billing/credits",
            maskedPath("https://www.perplexity.ai/rest/billing/credits?version=2.18&source=default"))
        assertEquals("api.moonshot.cn/x/<id>", maskedPath("https://api.moonshot.cn/x/1234567"))
        assertEquals("example.org/a/<id>/b", maskedPath("https://example.org/a/mario.rossi@gmail.com/b"))
        assertEquals("nonsense", maskedPath("nonsense"))
    }

    @Test fun outcomes() {
        assertEquals("ok", diagOutcome(200))
        assertEquals("accesso negato", diagOutcome(401))
        assertEquals("accesso negato", diagOutcome(403))
        assertEquals("troppe richieste", diagOutcome(429))
        assertEquals("errore del servizio", diagOutcome(500))
        assertEquals("errore del servizio", diagOutcome(503))
        assertEquals("risposta inattesa", diagOutcome(404))
    }

    @Test fun lineWithWrongCredentialShows401WithoutTheKey() {
        val at = Instant.parse("2026-11-30T10:15:30Z")
        val line = diagLine(at, "https://claude.ai/api/organizations?x=1", 401,
            """{"error":"invalid sk-ant-sid01-ABCDEFGHIJKLMNOPQRSTUV"}""", ZoneOffset.UTC)
        assertEquals(
            """2026-11-30 10:15:30 · claude · accesso negato · HTTP 401 · claude.ai/api/organizations · {"error":"invalid <rimosso>"}""",
            line,
        )
        assertFalse("ABCDEFGHIJ" in line)
        val rome = diagLine(at, "https://claude.ai/x", 200, "{}", ZoneId.of("Europe/Rome"))
        assertTrue(rome.startsWith("2026-11-30 11:15:30 · claude · ok · HTTP 200"))
    }

    @Test fun excerptIsMaskedFirstThenCutAndHasNoNewlines() {
        val at = Instant.parse("2026-11-30T10:15:30Z")
        // Il segreto sta a cavallo dei 300 caratteri: va tolto tutto, non solo la parte dopo il taglio.
        val body = "a".repeat(290) + " Bearer abcdefghijklmnopqrstuvwxyz0123456789\nriga2"
        val line = diagLine(at, "https://chatgpt.com/backend-api/wham/usage", 500, body, ZoneOffset.UTC)
        val excerpt = line.substringAfter("chatgpt.com/backend-api/wham/usage · ")
        assertTrue(excerpt.length <= DIAG_EXCERPT)
        assertFalse("abcdefghij" in line)
        assertFalse('\n' in line)
        assertTrue(line.contains("errore del servizio · HTTP 500"))
        assertEquals(DIAG_EXCERPT, diagLine(at, "https://x.ai/", 200, "b".repeat(1000), ZoneOffset.UTC)
            .substringAfter("x.ai/ · ").length)
    }

    @Test fun networkErrorLine() {
        val line = diagNetLine(Instant.parse("2026-11-30T10:15:30Z"), "https://api.kimi.com/coding/v1/usages?k=1",
            "UnknownHostException", ZoneOffset.UTC)
        assertEquals("2026-11-30 10:15:30 · kimi · errore di rete · HTTP – · api.kimi.com/coding/v1/usages · UnknownHostException", line)
    }

    @Test fun appendKeepsLast200WithoutNewlines() {
        var lines = emptyList<String>()
        for (i in 1..250) lines = appendDiag(lines, "riga $i")
        assertEquals(DIAG_MAX_LINES, lines.size)
        assertEquals("riga 51", lines.first())
        assertEquals("riga 250", lines.last())
        assertEquals(listOf("a b c"), appendDiag(emptyList(), "a\nb\rc"))
        assertEquals(listOf("2", "3"), appendDiag(listOf("1", "2"), "3", max = 2))
    }
}
