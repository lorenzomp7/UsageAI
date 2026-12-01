package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** Date enormi ignorate senza eccezioni (D10). Stessi casi di windows/tests/test_robustezza.py. */
class EpocaTest {
    private val now: Instant = Instant.parse("2026-11-27T12:00:00Z")

    @Test fun safeEpochSecondsRejectsInvalidValues() {
        assertNull(safeEpochSeconds(null))
        assertNull(safeEpochSeconds(Double.NaN))
        assertNull(safeEpochSeconds(Double.POSITIVE_INFINITY))
        assertNull(safeEpochSeconds(Double.NEGATIVE_INFINITY))
        assertNull(safeEpochSeconds(0.0))
        assertNull(safeEpochSeconds(-5.0))
        assertNull(safeEpochSeconds(32_503_680_001.0))
        assertNull(safeEpochSeconds(1e300))
    }

    @Test fun safeEpochSecondsReadsNormalValuesAndTheLimit() {
        assertEquals(Instant.ofEpochSecond(1_764_583_200), safeEpochSeconds(1.7645832E9))
        assertEquals(Instant.parse("3000-01-01T00:00:00Z"), safeEpochSeconds(32_503_680_000.0))
        assertEquals(Instant.parse("3000-01-01T00:00:00Z"), safeEpochSeconds(EPOCH_MAX_SECONDS.toDouble()))
    }

    @Test fun codexHugeResetGivesWindowWithoutReset() {
        val json = """{"plan_type":"plus","rate_limit":{
            "primary_window":{"used_percent":42,"reset_at":1e20,"limit_window_seconds":18000}}}"""
        val w = Parsers.codex(json).single()
        assertEquals(42.0, w.utilization, 0.0)
        assertNull(w.resetsAt)
    }

    @Test fun perplexityHugeExpiryGivesNoExpiringRow() {
        val json = """{"credit_grants":[{"type":"recurring","amount_cents":1000},
            {"type":"promotional","amount_cents":420,"expires_at_ts":1e300}],"total_usage_cents":100}"""
        val ws = Parsers.perplexity(json, now)
        assertFalse(ws.any { it.key == "perplexity:expiring" })
        assertEquals(listOf("perplexity:recurring", "perplexity:promo"), ws.map { it.key })
    }

    @Test fun jwtExpiryWithHugeExpIsNull() {
        val enc = java.util.Base64.getUrlEncoder().withoutPadding()
        val header = enc.encodeToString("""{"alg":"none"}""".toByteArray())
        val payload = enc.encodeToString("""{"exp":1e300}""".toByteArray())
        assertNull(Parsers.jwtExpiry("$header.$payload.firma"))
        val ok = enc.encodeToString("""{"exp":1800000000}""".toByteArray())
        assertEquals(Instant.ofEpochSecond(1_800_000_000), Parsers.jwtExpiry("$header.$ok.firma"))
    }

    @Test fun oauthCredentialWithHugeExpiryHasNoExpiry() {
        val t = Parsers.oauthCredential("""{"type":"oauth","access":"acc","expires_at":1e300}""")
        assertEquals("acc", t?.access)
        assertNull(t?.expiresAt)
    }

    // ---------------- Durate e scostamenti enormi (come D10), stessi casi di test_robustezza.py ----------------

    @Test fun safeDurationAndPlusSecondsRejectAbsurdValues() {
        for (v in listOf(1e20, 1e300, EPOCH_MAX_SECONDS + 1.0, Double.NaN, Double.POSITIVE_INFINITY, 0.0, -5.0, -1e20, null)) {
            assertNull(v.toString(), safeDurationSeconds(v))
            assertNull(v.toString(), safePlusSeconds(now, v))
        }
        assertEquals(Duration.ofHours(5), safeDurationSeconds(18000.0))
        assertEquals(now.plusSeconds(7200), safePlusSeconds(now, 7200.0))
        val toLimit = (EPOCH_MAX_SECONDS - now.epochSecond).toDouble()
        assertEquals(Instant.parse("3000-01-01T00:00:00Z"), safePlusSeconds(now, toLimit))
        assertNull(safePlusSeconds(now, toLimit + 1))   // oltre l'anno 3000
    }

    @Test fun codexHugeWindowLengthFallsBackToTheUsualOne() {
        val json = """{"plan_type":"plus","rate_limit":{
            "primary_window":{"used_percent":42,"reset_at":1764583200,"limit_window_seconds":1e20},
            "secondary_window":{"used_percent":7,"reset_at":1764583200,"limit_window_seconds":-1e20}}}"""
        val ws = Parsers.codex(json)
        assertEquals(listOf("codex:primary_window" to Duration.ofHours(5), "codex:secondary_window" to Duration.ofDays(7)),
            ws.map { it.key to it.length })
        assertEquals(listOf("Sessione 5 ore", "Settimana"), ws.map { it.label })
    }

    @Test fun kimiHugeResetAndLengthAreUnknown() {
        val json = """{"usage":{"used":1,"limit":10,"reset_in":1e20},
            "limits":[{"detail":{"used":1,"limit":4,"resetIn":1e20},"window":{"duration":1e20,"timeUnit":"DAY"}}]}"""
        val ws = Parsers.kimi(json, now)
        assertEquals(listOf(Triple("kimi:weekly", null, Duration.ofDays(7)), Triple("kimi:limit:0", null, null)),
            ws.map { Triple(it.key, it.resetsAt, it.length) })
        assertEquals("Limite 1", ws[1].label)
    }

    @Test fun oauthTokensWithHugeExpiresInHasNoKnownExpiry() {
        assertNull(Parsers.oauthTokens("""{"access_token":"acc","expires_in":1e20}""", now).expiresAt)
        assertNull(Parsers.oauthTokens("""{"access_token":"acc","expires_in":-1e20}""", now).expiresAt)
        // come un expires_in assente: vale la scadenza del JWT
        val enc = java.util.Base64.getUrlEncoder().withoutPadding()
        val jwt = enc.encodeToString("""{"alg":"none"}""".toByteArray()) + "." +
            enc.encodeToString("""{"exp":1800000000}""".toByteArray()) + ".firma"
        assertEquals(Instant.ofEpochSecond(1_800_000_000),
            Parsers.oauthTokens("""{"access_token":"$jwt","expires_in":1e20}""", now).expiresAt)
        assertEquals(now.plusSeconds(3600), Parsers.oauthTokens("""{"access_token":"acc","expires_in":3600}""", now).expiresAt)
    }

    @Test fun deviceCodesWithHugeExpiresInUseTheDefault() {
        val grok = Parsers.grokDeviceCode("""{"device_code":"dev","user_code":"ABCD-1234",
            "verification_uri":"https://accounts.x.ai/device","expires_in":1e20,"interval":5}""")
        assertEquals(600L, grok.expiresIn)
        val gh = githubDeviceCode("""{"device_code":"dev","user_code":"ABCD-1234",
            "verification_uri":"https://github.com/login/device","expires_in":1e20,"interval":5}""")
        assertEquals(900L, gh.expiresIn)
    }

    @Test fun ampTinyRateGivesNoResetAndNoLength() {
        val w = ampWindows("Signed in as utente\nAmp Free: \$4/\$100000000000000000000 remaining " +
            "(replenishes +\$0.0000000001/hour)", now, ZoneOffset.UTC).single()
        assertEquals("amp:free", w.key)
        assertNull(w.resetsAt)
        assertNull(w.length)
        assertEquals(100.0, w.utilization, 1e-9)
    }

    @Test fun geminiHugeRelativeResetIsUnknown() {
        assertNull(parseGeminiReset("Resets in 999999999999999999 days", now, ZoneOffset.UTC))
        assertEquals(now.plusSeconds(3 * 3600 + 20 * 60), parseGeminiReset("Resets in 3 hours 20 minutes", now, ZoneOffset.UTC))
    }
}
