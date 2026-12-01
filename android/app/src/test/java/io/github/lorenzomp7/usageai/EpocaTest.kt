package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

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
}
