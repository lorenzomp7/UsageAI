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

    /** Come windsurf.py (anno 3000): oltre → reset ignoto, mai eccezioni. Stessi casi di test_servizi_coding.py. */
    @Test fun openCodeDatesBeyondYear3000AreUnknown() {
        val now = Instant.ofEpochSecond(1_764_500_000)
        for (huge in listOf("1e18", "1e20", "\"1e20\"", "32503680001")) {
            val ws = openCodeUsage("""{"usage":{"rolling":{"usagePercent":1,"resetInSec":$huge},
                "weekly":{"usagePercent":2,"resetAt":$huge},"monthly":{"usagePercent":3}},"renewAt":$huge}""", now)
            assertEquals(huge, listOf("opencode:five_hour", "opencode:week", "opencode:month"), ws.map { it.key })
            assertEquals(huge, listOf(null, null, null), ws.map { it.resetsAt })
            assertEquals(huge, Duration.ofDays(30), ws[2].length)
            val console = openCodeConsole("""{"access":{"endsAt":$huge,"meters":{
                "fiveHour":{"usedMicroCents":1,"limitMicroCents":10,"resetInSec":$huge},
                "week":{"usedMicroCents":1,"limitMicroCents":10,"resetsAt":$huge},
                "month":{"usedMicroCents":1,"limitMicroCents":10}}}}""", now)
            assertEquals(huge, listOf(null, null, null), console.map { it.resetsAt })
        }
    }

    @Test fun openCodeDatesUpToYear3000StillWork() {
        val now = Instant.ofEpochSecond(1_764_500_000)
        val limit = 32_503_680_000L
        fun five(json: String) = openCodeUsage("""{"usage":{"rolling":$json}}""", now).single().resetsAt
        assertEquals(Instant.ofEpochSecond(limit), five("""{"usagePercent":1,"resetAt":$limit}"""))
        assertEquals(Instant.ofEpochSecond(limit), five("""{"usagePercent":1,"resetAt":${limit * 1000}}"""))
        assertEquals(Instant.ofEpochSecond(limit), five("""{"usagePercent":1,"resetInSec":${limit - 1_764_500_000}}"""))
        // resetIn fuori scala: vale resetAt
        assertEquals(Instant.parse("2026-12-01T00:00:00Z"),
            five("""{"usagePercent":1,"resetInSec":${limit - 1_764_500_000 + 1},"resetAt":"2026-12-01T00:00:00Z"}"""))
    }

    @Test fun bearerTokensWithControlCharactersAreRefusedWithoutEcho() {
        for (bad in listOf("segreto\nX-Evil: 1", "seg\treto", "seg\u0000reto", "seg\u0085reto", "segreto\u007f")) {
            for (what in listOf("Il token di Amp", "La chiave di OpenCode Go")) {
                val e = assertThrows<AuthException> { codingBearerToken(bad, what) }
                assertEquals("$what contiene caratteri non validi (a capo, tabulazioni o simili): incollalo di nuovo.", e.message)
                assertTrue(!e.message!!.contains("seg") && !e.message!!.contains("Evil"))
            }
        }
        assertEquals("tok", codingBearerToken(" tok\n", "Il token di Amp"))   // a capo solo ai lati: tolto come prima
        assertTrue(hasControlChars("a\u009fb"))
        assertTrue(!hasControlChars("àèì €"))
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

    // ---------------- Amp (mod. 17) ----------------

    @Test fun ampFreeDisplayFixture() {
        val now = Instant.ofEpochSecond(1_700_000_000)
        val ws = ampWindows(fixture("amp/display-free.AmpUsageParserTests_swift.txt"), now, ZoneOffset.UTC)
        assertEquals(listOf("amp:free", "amp:credits", "amp:ws:meow"), ws.map { it.key })
        val (free, credits, meow) = ws
        assertEquals("Amp Free", free.label)
        assertEquals(52.9, free.utilization, 1e-9)
        assertEquals(Duration.ofHours(24), free.length)
        assertEquals(now.plusSeconds(Math.round(5.29 / 0.42 * 3600)), free.resetsAt)
        assertEquals("Crediti personali", credits.label)
        assertEquals("25,64 $", credits.note)
        assertEquals(25.64, credits.amount!!, 1e-9)
        assertEquals("Crediti workspace meow", meow.label)
        assertEquals("10,22 $", meow.note)
        assertNull(meow.amount)
    }

    @Test fun ampTierDisplayFixture() {
        val now = Instant.parse("2026-09-16T12:00:00Z")
        val ws = ampWindows(fixture("amp/display-tier.AmpUsageParserTests_swift.txt"), now, ZoneOffset.UTC)
        assertEquals(listOf("amp:agent", "amp:credits"), ws.map { it.key })
        val agent = ws[0]
        assertEquals("Agent del piano Megawatt", agent.label)
        assertEquals(7.15, agent.utilization, 1e-9)
        assertEquals(Instant.parse("2026-10-13T00:00:00Z"), agent.resetsAt)
        assertEquals(Duration.ofDays(30), agent.length)
        assertEquals("20,00 $", ws[1].note)
        // senza «period»: reset tra N giorni o mesi, durata 30 giorni
        val days = ampWindows("Signed in as utente\nAmp Pro Tier: agent usage \$5 of \$10 remaining - resets upon renewal in 3 days", now, ZoneOffset.UTC).single()
        assertEquals(50.0, days.utilization, 1e-9)
        assertEquals(now.plusSeconds(3 * 86_400), days.resetsAt)
        val months = ampWindows("Signed in as utente\nAmp Pro Tier: agent usage \$10 of \$10 remaining, resets upon renewal in 1 month", now, ZoneOffset.UTC).single()
        assertEquals(Instant.parse("2026-10-16T12:00:00Z"), months.resetsAt)
        assertEquals(Duration.ofDays(30), months.length)
        // limite 0: niente riga
        assertThrows<ApiException> { ampWindows("Signed in as utente\nAmp Pro Tier: agent usage \$0 of \$0 remaining - resets upon renewal in 3 days", now) }
    }

    @Test fun ampApiFixtureAndFreeDollars() {
        val now = Instant.ofEpochSecond(1_700_005_000)
        val ws = ampWindows(ampDisplayText(fixture("amp/balance-info.costruita.json")), now, ZoneOffset.UTC)
        assertEquals(listOf("amp:free", "amp:credits", "amp:ws:Alpha Team", "amp:ws:Beta"), ws.map { it.key })
        val free = ws[0]
        assertEquals(40.0, free.utilization, 1e-9)
        assertEquals(Duration.ofHours(20), free.length)
        assertEquals(now.plusSeconds(8 * 3600), free.resetsAt)
        assertEquals("12,50 $", ws[1].note)
        assertEquals("1234,56 $", ws[2].note)
        assertEquals("7,00 $", ws[3].note)
    }

    @Test fun ampFreePercentResetsAtEightPmNewYork() {
        val winter = Instant.ofEpochSecond(1_700_000_000)   // 14/11/2023 17:13 a New York (EST)
        val w = ampWindows("Signed in as utente\nAmp Free: 80% remaining today (resets daily) - https://ampcode.com/settings", winter).single()
        assertEquals(20.0, w.utilization, 1e-9)
        assertEquals(Instant.parse("2023-11-15T01:00:00Z"), w.resetsAt)
        assertEquals(Duration.ofHours(24), w.length)
        assertEquals(Instant.parse("2026-07-02T00:00:00Z"), ampNextFreeReset(Instant.parse("2026-07-01T12:00:00Z")))   // EDT
        assertEquals(Instant.parse("2026-07-03T00:00:00Z"), ampNextFreeReset(Instant.parse("2026-07-02T00:00:00Z")))
        assertNull(ampWindows("Signed in as utente\nAmp Free: 61% remaining", winter).single().resetsAt)
    }

    @Test fun ampCleansAnsiAndBoldAndEnterprise() {
        val now = Instant.ofEpochSecond(1_700_000_000)
        val ws = ampWindows("\u001B[2mSigned in as utente (team)\u001B[0m\n**Amp Free:** 0% remaining today (resets daily)\n" +
            "**Workspace Acme Corp:** usage paid by your enterprise", now)
        assertEquals(listOf("amp:free", "amp:ent:Acme Corp"), ws.map { it.key })
        assertEquals(100.0, ws[0].utilization, 1e-9)
        assertEquals("Workspace Acme Corp", ws[1].label)
        assertEquals("pagato dall'azienda", ws[1].note)
    }

    @Test fun ampLegacySubscriptionLines() {
        val now = Instant.parse("2026-09-16T12:00:00Z")
        val w = ampWindows("Signed in as utente\nSubscription Megawatt: 68% other usage and 97% orb usage remaining - " +
            "resets upon renewal in 12 days - https://ampcode.com/settings", now, ZoneOffset.UTC).single()
        assertEquals("amp:agent", w.key)
        assertEquals("Agent del piano Megawatt", w.label)
        assertEquals(32.0, w.utilization, 1e-9)
        assertEquals(now.plusSeconds(12 * 86_400), w.resetsAt)
        assertEquals(Duration.ofDays(30), w.length)
        val pro = ampWindows("Signed in as utente\r\n**Amp Pro Subscription:** 150% other usage and 0% orb usage remaining " +
            "- resets upon renewal in 1 month\r\n", now, ZoneOffset.UTC).single()
        assertEquals("Agent del piano Pro", pro.label)
        assertEquals(0.0, pro.utilization, 1e-9)
        assertEquals(Instant.parse("2026-10-16T12:00:00Z"), pro.resetsAt)
        // la riga «Tier» vince sulla frase vecchia
        val ws = ampWindows("Signed in as utente\nAmp Pro Tier: agent usage \$5 of \$10 remaining - resets upon renewal in 3 days\n" +
            "Subscription Pro: 10% other usage and 10% orb usage remaining - resets upon renewal in 3 days", now, ZoneOffset.UTC)
        assertEquals(listOf("amp:agent" to 50.0), ws.map { it.key to it.utilization })
        // troppi giorni: non si legge
        assertTrue(assertThrows<ApiException> {
            ampWindows("Signed in as utente\nSubscription Pro: 10% other usage and 10% orb usage remaining - resets " +
                "upon renewal in 1201 days", now)
        }.formatChanged)
    }

    /** Come test_customer_id_in_camel_case_is_an_identifier: «customerid» fra le chiavi degli identificativi. */
    @Test fun customerIdInCamelCaseIsMaskedInTheLog() {
        assertEquals("""{"customerId": "<id>"}""", maskSecrets("""{"customerId": "cus_123"}"""))
    }

    @Test fun ampErrors() {
        val now = Instant.EPOCH
        assertTrue(assertThrows<ApiException> { ampWindows("", now) }.formatChanged)
        assertTrue(assertThrows<ApiException> { ampWindows("Signed in as utente\nNiente da leggere", now) }.formatChanged)
        assertEquals("Accesso ad Amp scaduto: esegui «amp login» o crea un token nuovo.",
            assertThrows<AuthException> { ampWindows("You are not logged in. Run amp login.", now) }.message)
        assertEquals("Accesso ad Amp scaduto: esegui «amp login» o crea un token nuovo.",
            assertThrows<AuthException> { ampDisplayText(fixture("amp/balance-info-auth.costruita.json")) }.message)
        assertEquals("Amp ha risposto con un errore: «boom».",
            assertThrows<ApiException> { ampDisplayText("""{"ok":false,"error":{"code":"x","message":"boom"}}""") }.message)
        assertTrue(assertThrows<ApiException> { ampDisplayText("""{"ok":true,"result":{}}""") }.formatChanged)
        assertEquals("Amp", PROVIDER_NAMES["amp"])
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
        // Piano «Teams» fino al 31/12/2026; la % del giorno manca ma il reset c'è → niente riga, come CodexBar
        // (prima era un falso 100% usato).
        val info = pbEncode(listOf(PbField(2, PbValue.Bytes("Teams".toByteArray()))))
        val end = pbEncode(listOf(PbField(1, PbValue.Varint(1_798_675_200)), PbField(2, PbValue.Varint(5))))
        val status = pbEncode(listOf(
            PbField(1, PbValue.Bytes(info)),
            PbField(3, PbValue.Bytes(end)),
            PbField(17, PbValue.Varint(1_764_583_200)),
        ))
        val ws = windsurfWindows(pbEncode(listOf(PbField(1, PbValue.Bytes(status)))), Instant.ofEpochSecond(1_764_500_000), ZoneOffset.UTC)
        assertEquals(listOf("windsurf:plan"), ws.map { it.key })
        assertEquals("Teams · fino al 31/12", ws[0].note)
        val onlyReset = pbEncode(listOf(PbField(17, PbValue.Varint(1_764_583_200)), PbField(18, PbValue.Varint(1_764_928_800))))
        assertTrue(assertThrows<ApiException> {
            windsurfWindows(pbEncode(listOf(PbField(1, PbValue.Bytes(onlyReset)))), Instant.ofEpochSecond(1_764_500_000))
        }.formatChanged)
        // uno zero scritto esplicitamente vale
        val zero = pbEncode(listOf(PbField(14, PbValue.Varint(0)), PbField(17, PbValue.Varint(1_764_583_200))))
        val day = windsurfWindows(pbEncode(listOf(PbField(1, PbValue.Bytes(zero)))), Instant.ofEpochSecond(1_764_500_000)).single()
        assertEquals("windsurf:day", day.key)
        assertEquals(100.0, day.utilization, 1e-9)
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

    @Test fun windsurfAuthRefusesControlCharactersWithoutEcho() {
        val base = mapOf("devin_session_token" to "s", "devin_auth1_token" to "a", "devin_account_id" to "acc",
            "devin_primary_org_id" to "org")
        for (field in base.keys) {
            val values = base + (field to "segreto\r\nX-Evil: 1")
            val json = kotlinx.serialization.json.JsonObject(values.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }).toString()
            val e = assertThrows<AuthException> { windsurfAuth(json) }
            assertTrue(e.message!!.contains("caratteri di controllo"))
            assertTrue(!e.message!!.contains("segreto") && !e.message!!.contains("Evil"))
        }
        assertThrows<AuthException> {
            windsurfAuth("""{"devin_session_token":"s\u007f","devin_auth1_token":"a","devin_account_id":"acc","devin_primary_org_id":"org"}""")
        }
    }

    @Test fun windsurfLoginReadsKeysOnlyFromWindsurfOrDevin() {
        for (ok in listOf("https://windsurf.com/profile", "https://www.windsurf.com/x", "https://WINDSURF.com./",
                "https://app.devin.ai/login?x=1", "https://a.b.windsurf.com")) {
            assertTrue(ok, windsurfLoginHostOk(ok))
        }
        for (bad in listOf(null, "", "about:blank", "http://windsurf.com/profile", "https://evilwindsurf.com/",
                "https://windsurf.com.evil.io/", "https://devin.ai/", "https://x.app.devin.ai/", "https://accounts.google.com/",
                "https://evil.io/#windsurf.com", "https://windsurf.com@evil.io/", "javascript:alert(1)", "not a url")) {
            assertTrue(bad.toString(), !windsurfLoginHostOk(bad))
        }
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
