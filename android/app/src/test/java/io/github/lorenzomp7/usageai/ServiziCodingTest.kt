package io.github.lorenzomp7.usageai

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * Servizi per chi programma della quarta tornata (B1): OpenCode (mod. 16), Amp (mod. 17), Windsurf (mod. 18) e
 * codifica protobuf. Stessi casi di windows/tests/test_servizi_coding.py. Le fixture «costruita» vanno confermate
 * con una registrazione vera.
 */
class ServiziCodingTest {

    private fun fixtureFile(path: String): File =
        listOf(File("../../fixtures/$path"), File("../fixtures/$path"), File("fixtures/$path")).first { it.exists() }

    private fun fixture(path: String): String = fixtureFile(path).readText()

    /** Fixture .hex: righe con # = commenti, gli spazi non contano. */
    private fun hexFixture(path: String): ByteArray {
        val hex = fixture(path).lines().filterNot { it.trimStart().startsWith("#") }.joinToString("").filterNot { it.isWhitespace() }
        return ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
        try { block() } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        fail("doveva lanciare ${T::class.simpleName}")
        throw IllegalStateException()
    }

    private fun hex(b: ByteArray): String = b.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }

    // ---------------- Infrastruttura: codifica protobuf ----------------

    @Test fun pbEncodeRoundTripsThroughPbDecode() {
        val fields = listOf(
            PbField(1, PbValue.Bytes("tok".toByteArray())),
            PbField(2, PbValue.Varint(1)),
            PbField(3, PbValue.Varint(-1)),                 // 10 byte
            PbField(4, PbValue.Varint(Long.MIN_VALUE)),     // 10 byte
            PbField(5, PbValue.Varint(300)),
            PbField(6, PbValue.Fixed64(-2)),
            PbField(7, PbValue.Fixed32(123_456)),
            PbField(536_870_911, PbValue.Bytes(ByteArray(0))),
        )
        val bytes = pbEncode(fields)
        val back = pbDecode(bytes)
        assertEquals(fields.map { it.number }, back.map { it.number })
        for ((a, b) in fields.zip(back)) {
            when (val v = a.value) {
                is PbValue.Bytes -> assertArrayEquals(v.b, (b.value as PbValue.Bytes).b)
                else -> assertEquals(v, b.value)
            }
        }
        assertEquals(1 + 10, pbEncodeField(3, PbValue.Varint(-1)).size)
        assertEquals("08 ac 02", hex(pbEncodeField(1, PbValue.Varint(300))))
    }

    // ---------------- OpenCode (mod. 16) ----------------

    @Test fun openCodeTellsKeyFromCookie() {
        assertEquals(false, openCodeIsCookie("abc"))
        assertEquals(false, openCodeIsCookie("  sk-opencode-123  "))
        assertEquals(true, openCodeIsCookie("auth=x; a=b"))
        assertEquals(true, openCodeIsCookie("Cookie: __Host-console_session=abc"))
    }

    @Test fun openCodeApiFixture() {
        val now = Instant.parse("2026-12-01T10:00:00Z")
        val ws = openCodeUsage(fixture("opencode/go-usage.costruita.json"), now)
        assertEquals(listOf("opencode:five_hour", "opencode:week", "opencode:month"), ws.map { it.key })
        val (five, week, month) = ws
        assertEquals("Sessione 5 ore", five.label)
        assertEquals(1.0, five.utilization, 1e-9)   // l'API dà già 0-100: 1 è l'1%, non il 100%
        assertEquals(now.plusSeconds(3600), five.resetsAt)
        assertEquals(Duration.ofHours(5), five.length)
        assertEquals("Settimana", week.label)
        assertEquals(35.5, week.utilization, 1e-9)
        assertEquals(now.plusSeconds(259_200), week.resetsAt)
        assertEquals("Mese", month.label)
        assertEquals(12.0, month.utilization, 1e-9)
        assertEquals(now.plusSeconds(1_209_600), month.resetsAt)
        assertEquals(monthLengthEndingAt(now.plusSeconds(1_209_600)), month.length)
        assertTrue(ws.all { it.provider == "opencode" && !it.isInfo })
    }

    @Test fun openCodeApiVariants() {
        val now = Instant.parse("2026-12-01T10:00:00Z")
        // senza weekly niente riga; reset in millisecondi e ISO; mese senza reset → renewAt
        val ws = openCodeUsage("""{"usage":{"rolling":{"used_percent":"40","resetAt":1764597600000},
            "monthly":{"used":5,"limit":20},"renew_at":"2026-12-15T00:00:00Z"}}""", now)
        assertEquals(listOf("opencode:five_hour", "opencode:month"), ws.map { it.key })
        assertEquals(40.0, ws[0].utilization, 1e-9)
        assertEquals(Instant.ofEpochMilli(1_764_597_600_000), ws[0].resetsAt)
        assertEquals(25.0, ws[1].utilization, 1e-9)
        assertEquals(Instant.parse("2026-12-15T00:00:00Z"), ws[1].resetsAt)
        // senza reset da nessuna parte: resetsAt null
        val noReset = openCodeUsage("""{"usage":{"rolling":{"usagePercent":150}}}""", now).single()
        assertNull(noReset.resetsAt)
        assertEquals(100.0, noReset.utilization, 1e-9)
        val e = assertThrows<ApiException> { openCodeUsage("""{"usage":{"weekly":{"usagePercent":3}}}""", now) }
        assertEquals("Risposta di OpenCode cambiata.", e.message)
        assertTrue(e.formatChanged)
        assertTrue(assertThrows<ApiException> { openCodeUsage("[]", now) }.formatChanged)
    }

    @Test fun openCodeOrgIdPicksWorkspace() {
        assertEquals("wrk_01JEXAMPLEWORK", openCodeOrgId(fixture("opencode/console-orgs.costruita.json")))
        assertEquals("org_abc", openCodeOrgId("""{"data":[{"id":"x"},{"id":"org_abc"}]}"""))
        assertNull(openCodeOrgId("""[{"id":"usr_1"}]"""))
        assertNull(openCodeOrgId("non json"))
    }

    @Test fun openCodeConsoleFixture() {
        val now = Instant.parse("2026-12-01T10:00:00Z")
        val ws = openCodeConsole(fixture("opencode/console-go-status.costruita.json"), now)
        assertEquals(listOf("opencode:five_hour", "opencode:week", "opencode:month"), ws.map { it.key })
        val (five, week, month) = ws
        assertEquals(41.6667, five.utilization, 1e-3)
        assertEquals(Instant.parse("2026-12-01T15:00:00Z"), five.resetsAt)
        assertEquals(25.0, week.utilization, 1e-9)
        assertNull(week.resetsAt)
        assertEquals(Duration.ofDays(7), week.length)
        assertEquals(25.0, month.utilization, 1e-9)
        assertEquals(Instant.parse("2026-12-20T00:00:00Z"), month.resetsAt)   // da access.endsAt
        assertEquals(monthLengthEndingAt(Instant.parse("2026-12-20T00:00:00Z")), month.length)
    }

    @Test fun openCodeConsoleWithoutGo() {
        val now = Instant.EPOCH
        for (body in listOf("null", """{"access":null}""")) {
            val e = assertThrows<ApiException> { openCodeConsole(body, now) }
            assertEquals("Nessun abbonamento OpenCode Go su questo account.", e.message)
            assertEquals(false, e.formatChanged)
        }
        assertTrue(assertThrows<ApiException> { openCodeConsole("""{"access":{"meters":{}}}""", now) }.formatChanged)
    }

    @Test fun openCodeZenBalanceRow() {
        val w = openCodeZenBalance(fixture("opencode/billing-status.costruita.json"))!!
        assertEquals("opencode:zen", w.key)
        assertEquals("Saldo Zen", w.label)
        assertEquals("4,20 $", w.note)
        assertEquals(4.2, w.amount!!, 1e-9)
        assertTrue(w.isInfo)
        val neg = openCodeZenBalance("""{"billingMode":"prepaid","mode":"pay-as-you-go","balanceMicroCents":"-100000000"}""")!!
        assertEquals("-1,00 $", neg.note)
        assertEquals(-1.0, neg.amount!!, 1e-9)
        assertNull(openCodeZenBalance("""{"billingMode":"seat","mode":"pay-as-you-go","balanceMicroCents":"420000000"}"""))
        assertNull(openCodeZenBalance("""{"billingMode":"prepaid","mode":"invoiceable","balanceMicroCents":"420000000"}"""))
        assertNull(openCodeZenBalance("""{"billingMode":"prepaid","mode":"pay-as-you-go","balanceMicroCents":"4.2"}"""))
        assertEquals("OpenCode", PROVIDER_NAMES["opencode"])
    }

    // ---------------- Windsurf (mod. 18) ----------------

    @Test fun windsurfRequestBytes() {
        assertEquals("0a 03 74 6f 6b 10 01", hex(windsurfRequest("tok")))
    }

    @Test fun windsurfFixtureGivesDayWeekAndPlan() {
        val ws = windsurfWindows(hexFixture("windsurf/plan-status.costruita.hex"), Instant.ofEpochSecond(1_764_500_000), ZoneOffset.UTC)
        assertEquals(listOf("windsurf:day", "windsurf:week", "windsurf:plan"), ws.map { it.key })
        val (day, week, plan) = ws
        assertEquals("Giorno", day.label)
        assertEquals(28.0, day.utilization, 1e-9)
        assertEquals(Instant.ofEpochSecond(1_764_583_200), day.resetsAt)
        assertEquals(Duration.ofDays(1), day.length)
        assertEquals("Settimana", week.label)
        assertEquals(60.0, week.utilization, 1e-9)
        assertEquals(Instant.ofEpochSecond(1_764_928_800), week.resetsAt)
        assertEquals(Duration.ofDays(7), week.length)
        assertTrue(plan.isInfo)
        assertEquals("Piano", plan.label)
        assertEquals("Pro", plan.note)
        assertTrue(ws.all { it.provider == "windsurf" })
    }

    @Test fun windsurfPlanEndAndMissingZero() {
        // Piano «Teams» fino al 31/12/2026; la % del giorno manca (zero in protobuf 3) ma il reset c'è → 100% usato.
        val info = pbEncode(listOf(PbField(2, PbValue.Bytes("Teams".toByteArray()))))
        val end = pbEncode(listOf(PbField(1, PbValue.Varint(1_798_675_200)), PbField(2, PbValue.Varint(5))))
        val status = pbEncode(listOf(
            PbField(1, PbValue.Bytes(info)),
            PbField(3, PbValue.Bytes(end)),
            PbField(17, PbValue.Varint(1_764_583_200)),
        ))
        val ws = windsurfWindows(pbEncode(listOf(PbField(1, PbValue.Bytes(status)))), Instant.ofEpochSecond(1_764_500_000), ZoneOffset.UTC)
        assertEquals(listOf("windsurf:day", "windsurf:plan"), ws.map { it.key })
        assertEquals(100.0, ws[0].utilization, 1e-9)
        assertEquals("Teams · fino al 31/12", ws[1].note)
    }

    @Test fun windsurfAuthAcceptsSnakeAndCamelCase() {
        val snake = """{"devin_session_token":"s","devin_auth1_token":"a","devin_account_id":"acc","devin_primary_org_id":"org"}"""
        assertEquals(WindsurfAuth("s", "a", "acc", "org"), windsurfAuth(snake))
        val camel = "{\n  \"devinSessionToken\": \"s\",\n  \"auth1Token\": \"a\",\n  \"accountId\": \"acc\",\n  \"primaryOrgId\": \"org\"\n}"
        assertEquals(WindsurfAuth("s", "a", "acc", "org"), windsurfAuth(camel))
        assertEquals(WindsurfAuth("s", "a", "acc", "org"), windsurfAuth("'$snake'"))
        assertNull(windsurfAuth("""{"devin_session_token":"s","devin_auth1_token":"a","devin_account_id":"acc"}"""))
        assertNull(windsurfAuth("""{"devin_session_token":" ","devin_auth1_token":"a","devin_account_id":"acc","devin_primary_org_id":"org"}"""))
        assertNull(windsurfAuth("non è json"))
    }

    @Test fun windsurfTruncatedBytesAreUnreadable() {
        val good = hexFixture("windsurf/plan-status.costruita.hex")
        val e = assertThrows<ApiException> { windsurfWindows(good.copyOf(good.size - 3), Instant.EPOCH) }
        assertEquals("Risposta di Windsurf non leggibile.", e.message)
        assertTrue(e.formatChanged)
        val noStatus = assertThrows<ApiException> { windsurfWindows(pbEncode(listOf(PbField(2, PbValue.Varint(1)))), Instant.EPOCH) }
        assertEquals("Risposta di Windsurf non leggibile.", noStatus.message)
        assertEquals("Risposta di Windsurf non leggibile.",
            assertThrows<ApiException> { windsurfWindows(ByteArray(0), Instant.EPOCH) }.message)
    }

    @Test fun windsurfNameAndService() {
        assertEquals("Windsurf", PROVIDER_NAMES["windsurf"])
    }
}
