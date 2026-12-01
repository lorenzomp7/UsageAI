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
    // Generati da VETTORI di windows/tests/test_icona_diagnosi.py: devono restare uguali.
    private val vectors = listOf(
        "token eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcDEF123_-x fine" to
            "token <rimosso> fine",
        "{\"error\":\"invalid sk-ant-sid01-ABCDEFGHIJKLMNOPQRSTUV\"}" to
            "{\"error\":\"invalid <rimosso>\"}",
        "Authorization: Bearer abc.def-123" to
            "Authorization: <rimosso>",
        "{\"detail\":\"use Bearer abcdef123456 please\"}" to
            "{\"detail\":\"use Bearer <rimosso> please\"}",
        "Cookie: sessionKey=abc123; lastActiveOrg=3f2504e0-4f89-41d3-9a0c-0305e82c3301" to
            "Cookie: <rimosso>",
        "sessionKey=abcDEF123456; theme=dark" to
            "sessionKey=<rimosso>; theme=dark",
        "{\"access_token\":\"ya29.a0AfH6SMB\",\"expires_in\":3599}" to
            "{\"access_token\":\"<rimosso>\",\"expires_in\":3599}",
        "{\"msg\":\"logged as mario.rossi@gmail.com\"}" to
            "{\"msg\":\"logged as utente@example.com\"}",
        "{\"email\":\"mario.rossi@gmail.com\"}" to
            "{\"email\":\"<rimosso>\"}",
        "org 3f2504e0-4f89-41d3-9a0c-0305e82c3301 ok" to
            "org <id> ok",
        "{\"name\":\"Lorenzo\",\"limit_name\":\"Fable\",\"utilization\":42.5}" to
            "{\"name\":\"<id>\",\"limit_name\":\"Fable\",\"utilization\":42.5}",
        "{\"user_id\":123456789,\"used\":12}" to
            "{\"user_id\":<id>,\"used\":12}",
        "[\\\"display_name\\\":\\\"Mario Rossi\\\",\\\"percent\\\":40]" to
            "[\\\"display_name\\\":\\\"<id>\\\",\\\"percent\\\":40]",
        "__Secure-next-auth.session-token=abc123def; path=/" to
            "__Secure-next-auth.session-token=<rimosso>; path=/",
        "see https://claude.ai/login?code=SECRET123&state=x now" to
            "see https://claude.ai/login?<rimosso> now",
        "pat ghp_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123 end" to
            "pat <rimosso> end",
        "x Q2xhdWRlQ29kZVNlc3Npb25Ub2tlbjEyMzQ1Njc4OTBhYmNkZWY y" to
            "x <rimosso> y",
        "{\"device_code\":\"GmRhmhcxhwAzkoEqiMEg_DnyEysNkuNhszIySk9eS\",\"user_code\":\"WDJB-MJHT\",\"interval\":5}" to
            "{\"device_code\":\"<rimosso>\",\"user_code\":\"<rimosso>\",\"interval\":5}",
        "ory_session_abcdefgh=MTY5ODc2; csrf_token=1" to
            "ory_session_abcdefgh=<rimosso>; csrf_token=<rimosso>",
        "WorkosCursorSessionToken=user_01ABC%3A%3Axyz" to
            "WorkosCursorSessionToken=<rimosso>",
        "{\"phone\":393331234567,\"total_tokens\":5000}" to
            "{\"phone\":<rimosso>,\"total_tokens\":<rimosso>}",
        "{\"user_code\":48213907,\"session_id\":9876543210,\"token\":1234567,\"used\":3}" to
            "{\"user_code\":<rimosso>,\"session_id\":<rimosso>,\"token\":<rimosso>,\"used\":3}",
        "sk-or-v1-abcdef and sk-proj1234567890abcdefghij and xai-ABCDEFGHIJKLMNOPQRSTUVWX" to
            "<rimosso> and <rimosso> and <rimosso>",
        "key sk-" + "proj-AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_abcdefghij end" to
            "key <rimosso> end",
        "{\"login\":\"mario-rossi\",\"access_type_sku\":\"free_limited_copilot\",\"analytics_tracking_id\":\"0123456789abcdef0123456789abcdef\",\"assigned_date\":null,\"chat_enabled\":true,\"organization_login_list\":[\"acme-corp\",\"open-source-org\"],\"organization_list\":[{\"login\":\"acme-corp\",\"name\":\"Acme\"}],\"limited_user_quotas\":{\"chat\":500,\"completions\":4000}}" to
            "{\"login\":\"<id>\",\"access_type_sku\":\"free_limited_copilot\",\"analytics_tracking_id\":\"<id>\",\"assigned_date\":null,\"chat_enabled\":true,\"organization_login_list\":<id>,\"organization_list\":<id>,\"limited_user_quotas\":{\"chat\":500,\"completions\":4000}}",
        "{\"user\":{\"id\":\"user-AbCdEf1234567890\",\"name\":\"Mario Rossi\",\"email\":\"mario.rossi@gmail.com\",\"image\":\"https://s.gravatar.com/avatar/abc?s=480\",\"picture\":\"https://lh3.googleusercontent.com/a/xyz\",\"idp\":\"google-oauth2\",\"iat\":1732960000,\"mfa\":false},\"expires\":\"2026-12-30T10:00:00.000Z\",\"account\":{\"id\":\"3f2504e0-4f89-41d3-9a0c-0305e82c3301\",\"planType\":\"plus\",\"structure\":\"personal\"},\"accessToken\":\"eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ1c2VyIn0.sig123\",\"authProvider\":\"openai\"}" to
            "{\"user\":{\"id\":\"<id>\",\"name\":\"<id>\",\"email\":\"<rimosso>\",\"image\":\"<id>\",\"picture\":\"<id>\",\"idp\":\"google-oauth2\",\"iat\":1732960000,\"mfa\":false},\"expires\":\"2026-12-30T10:00:00.000Z\",\"account\":{\"id\":\"<id>\",\"planType\":\"plus\",\"structure\":\"personal\"},\"accessToken\":\"<rimosso>\",\"authProvider\":\"openai\"}",
        "{\"device_auth_id\":\"deviceauth_0123456789abcdef\",\"user_code\":\"ABCD-EFGH\",\"interval\":\"5\",\"expires_at\":\"2026-11-30T10:30:00Z\"}" to
            "{\"device_auth_id\":\"<rimosso>\",\"user_code\":\"<rimosso>\",\"interval\":\"5\",\"expires_at\":\"2026-11-30T10:30:00Z\"}",
        "{\"tokens\":{\"id_token\":\"x\",\"access_token\":\"y\"},\"used\":3}" to
            "{\"tokens\":<rimosso>,\"used\":3}",
        "\"{\\\"user\\\":{\\\"id\\\":\\\"u-1\\\",\\\"email\\\":\\\"a@b.co\\\"}}\"" to
            "\"{\\\"user\\\":{\\\"id\\\":\\\"<id>\\\",\\\"email\\\":\\\"<rimosso>\\\"}}\"",
        "{\"access_token\":\"abc" to
            "{\"access_token\":\"<rimosso>\"",
        "key AI" + "zaSyA1234567890abcdefghijklmnopqrstuv end" to
            "key <rimosso> end",
        "key AI" + "zaSyA1234567890abcdefghijklmnopqrstuvWXYZ_-9 end" to
            "key <rimosso> end",
        "cf_clearance=Abc.123-xyz; __cf_bm=x" to
            "cf_clearance=<rimosso>; __cf_bm=x",
        "{\"cf_clearance\":\"abc\"}" to
            "{\"cf_clearance\":\"<rimosso>\"}",
        "{\"headers\":{\"x-api-key\":\"abc123\",\"Cookie\":\"sessionKey=x\"}}" to
            "{\"headers\":{\"x-api-key\":\"<rimosso>\",\"Cookie\":\"<rimosso>\"}}",
        "set-cookie: __Host-session=abc; Path=/\nok" to
            "set-cookie: <rimosso>\nok",
        "città 😀 Bearer abc123 ünï mario.rossi@gmail.com" to
            "città 😀 Bearer <rimosso> ünï utente@example.com",
        "éghp_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123 fine" to
            "é<rimosso> fine",
        "{\"name\":\"Zoë Müller\",\"città\":\"Milano\"}" to
            "{\"name\":\"<id>\",\"città\":\"Milano\"}",
        "scrivi a zoë.müller@città.it ora" to
            "scrivi a utente@example.com ora",
        "contatto «mario@x.it», grazie" to
            "contatto «utente@example.com», grazie",
        "usa Bearer\u00a0abc.def-123 qui" to
            "usa Bearer <rimosso> qui",
        "usa Bearer\u3000abc qui" to
            "usa Bearer <rimosso> qui",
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
        assertEquals("moonshot", serviceOfUrl("https://api.moonshot.cn/v1/x"))   // mod. 47: saldo della piattaforma API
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
        assertEquals("example.org/u/<id>/x", maskedPath("https://example.org/u/mario.rossi%40gmail.com/x"))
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
        // risposte 2xx: niente estratto (contengono i dati dell'account)
        assertEquals("2026-11-30 11:15:30 · claude · ok · HTTP 200 · claude.ai/x",
            diagLine(at, "https://claude.ai/x", 200, """{"email":"a@b.co"}""", ZoneId.of("Europe/Rome")))
        assertTrue(diagLine(at, "https://claude.ai/x", 204, "x", ZoneOffset.UTC).endsWith("HTTP 204 · claude.ai/x"))
    }

    private val token = "Zx9" + "aB3_-cD4eF5gH6iJ7kL8mN9oP0qR1sT2uV3wX4yZ"   // riconosciuto solo dalla lunghezza

    @Test fun excerptIsMaskedFirstThenCutAndHasNoNewlines() {
        val at = Instant.parse("2026-11-30T10:15:30Z")
        // Il token comincia al carattere 280: tagliato a 300 ne resterebbero 20, troppo pochi per riconoscerlo.
        val body = "a".repeat(279) + " " + token + "\nriga2"
        val line = diagLine(at, "https://chatgpt.com/backend-api/wham/usage", 500, body, ZoneOffset.UTC)
        assertEquals("a".repeat(279) + " <rimosso> riga2", line.substringAfter("chatgpt.com/backend-api/wham/usage · "))
        assertFalse(token.take(10) in line)
        assertFalse('\n' in line)
        assertTrue(line.contains("errore del servizio · HTTP 500"))
        assertEquals(DIAG_EXCERPT, diagLine(at, "https://x.ai/", 500, "b".repeat(1000), ZoneOffset.UTC)
            .substringAfter("x.ai/ · ").length)
        // taglio per caratteri Unicode, come in Python: nessuna coppia surrogata spezzata
        val emoji = diagLine(at, "https://x.ai/", 500, "a" + "😀".repeat(400), ZoneOffset.UTC).substringAfter("x.ai/ · ")
        assertEquals("a" + "😀".repeat(299), emoji)
    }

    @Test fun longBodiesAreFastAndLeaveNoBrokenSecrets() {
        val at = Instant.parse("2026-11-30T10:15:30Z")
        val rnd = java.util.Random(41)
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val b64 = String(CharArray(100_000) { alphabet[rnd.nextInt(alphabet.length)] })
        for (body in listOf(b64, "x".repeat(100_000), "a@".repeat(50_000), "{\"name\":\"" + "y".repeat(100_000),
            "é".repeat(100_000))) {
            val t0 = System.nanoTime()
            val line = diagLine(at, "https://claude.ai/api/x", 500, body, ZoneOffset.UTC)
            assertTrue(body.take(20), (System.nanoTime() - t0) / 1_000_000 < 2000)
            assertTrue(line.length < 400)
        }
        val line = diagLine(at, "https://claude.ai/api/x", 500, b64, ZoneOffset.UTC)
        assertFalse((0 until b64.length - 12).any { b64.substring(it, it + 12) in line })
        // Segreto a cavallo del prefisso mascherato: ne restano 23 caratteri, troppo pochi per riconoscerlo.
        val body = "Q1".repeat((16384 - 24) / 2) + " " + token
        val cut = diagLine(at, "https://claude.ai/api/x", 500, body, ZoneOffset.UTC)
        assertFalse(token.take(10) in cut)
        assertTrue(cut.endsWith("claude.ai/api/x · "))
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

    @Test fun repeatedRequestsBecomeOneLine() {
        val poll = " · codex · accesso negato · HTTP 403 · auth.openai.com/api/accounts/deviceauth/token · {}"
        var lines = listOf("2026-11-30 10:00:00 · claude · ok · HTTP 200 · claude.ai/x")
        lines = appendDiag(lines, "2026-11-30 10:00:05$poll")
        lines = appendDiag(lines, "2026-11-30 10:00:10$poll")
        lines = appendDiag(lines, "2026-11-30 10:00:15$poll")
        assertEquals(listOf("2026-11-30 10:00:00 · claude · ok · HTTP 200 · claude.ai/x",
            "2026-11-30 10:00:15$poll (×3)"), lines)
        lines = appendDiag(lines, "2026-11-30 10:00:20 · codex · ok · HTTP 200 · auth.openai.com/oauth/token")
        assertEquals(3, lines.size)
        assertEquals(listOf("x", "x"), appendDiag(listOf("x"), "x"))   // righe senza « · »: restano separate
    }
}
