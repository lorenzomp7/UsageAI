package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant

/** Servizi nuovi della terza tornata (B1): z.ai, DeepSeek, crediti in scadenza, gRPC-web. Stessi casi di test_servizi_nuovi.py. */
class ServiziNuoviTest {

    private fun fixture(path: String): String {
        val f = listOf(File("../../fixtures/$path"), File("../fixtures/$path"), File("fixtures/$path")).first { it.exists() }
        return f.readText()
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
        try { block() } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        fail("doveva lanciare ${T::class.simpleName}")
        throw IllegalStateException()
    }

    // ---------------- z.ai (mod. 13) ----------------

    @Test fun zaiTargetChoosesHostFromPrefix() {
        assertEquals("https://open.bigmodel.cn/api/monitor/usage/quota/limit" to "abc", Parsers.zaiTarget("cn:abc"))
        assertEquals("https://open.bigmodel.cn/api/monitor/usage/quota/limit" to "abc", Parsers.zaiTarget(" CN: abc "))
        assertEquals("https://api.z.ai/api/monitor/usage/quota/limit" to "abc", Parsers.zaiTarget(" abc "))
    }

    @Test fun zaiFixtureFromCodexBarTests() {
        val now = Instant.ofEpochSecond(1_785_816_000)
        val ws = Parsers.zai(fixture("zai/quota-limit.codexbar_tests.json"), now)
        assertEquals(listOf("zai:18000s", "zai:604800s", "zai:mcp"), ws.map { it.key })
        val (five, week, mcp) = ws
        assertEquals("Sessione 5 ore", five.label)
        assertEquals(25.0, five.utilization, 1e-9)
        assertEquals(Instant.ofEpochSecond(1_785_816_000), five.resetsAt)
        assertEquals(Duration.ofHours(5), five.length)
        assertEquals("Settimana", week.label)
        assertEquals(9.0, week.utilization, 1e-9)
        assertEquals(Instant.ofEpochSecond(1_786_291_200), week.resetsAt)
        assertEquals("Strumenti MCP · Mese", mcp.label)
        assertEquals(22.4, mcp.utilization, 1e-9)   // dai campi (224 su 1000), non da «percentage» = 22
        assertEquals(Duration.ofDays(30), mcp.length)
        assertNull(mcp.resetsAt)
        assertTrue(ws.none { it.isInfo })
        assertEquals("z.ai · Sessione 5 ore", five.fullLabel)
    }

    @Test fun zaiCreditLimitFixture() {
        val now = Instant.ofEpochSecond(1_786_073_946)
        val ws = Parsers.zai(fixture("zai/quota-limit-credit.codexbar_tests.json"), now)
        assertEquals(listOf("zai:18000s", "zai:604800s"), ws.map { it.key })
        assertEquals(5.0, ws[0].utilization, 1e-9)
        assertEquals(10.0, ws[1].utilization, 1e-9)
        assertEquals(Instant.ofEpochMilli(1_786_073_946_574), ws[0].resetsAt)
    }

    @Test fun zaiPercentFromFieldsWithoutPercentage() {
        val json = """{"success":true,"data":{"limits":[
            {"type":"TOKENS_LIMIT","unit":3,"number":5,"usage":200,"remaining":150}]}}"""
        assertEquals(25.0, Parsers.zai(json, Instant.EPOCH).single().utilization, 1e-9)
    }

    @Test fun zaiFiveHourResetTooFarIsDropped() {
        val now = Instant.parse("2026-12-01T10:00:00Z")
        fun json(resetMs: Long) = """{"data":{"limits":[{"type":"TOKENS_LIMIT","unit":3,"number":5,"percentage":40,
            "nextResetTime":$resetMs},{"type":"TOKENS_LIMIT","unit":6,"number":1,"percentage":10,
            "nextResetTime":${now.plus(Duration.ofDays(6)).toEpochMilli()}}]}}"""
        val ok = now.plus(Duration.ofHours(5)).plusSeconds(60)
        assertEquals(ok, Parsers.zai(json(ok.toEpochMilli()), now)[0].resetsAt)
        val far = Parsers.zai(json(ok.plusSeconds(1).toEpochMilli()), now)
        assertNull(far[0].resetsAt)
        assertEquals(40.0, far[0].utilization, 1e-9)
        assertEquals(now.plus(Duration.ofDays(6)), far[1].resetsAt)   // la settimana non si tocca
    }

    @Test fun zaiUnknownUnitGoesLastWithoutDuration() {
        val json = """{"data":{"limits":[{"type":"TOKENS_LIMIT","unit":9,"number":2,"percentage":70},
            {"type":"TOKENS_LIMIT","unit":6,"number":1,"percentage":10},{"type":"SOMETHING_NEW","percentage":99}]}}"""
        val ws = Parsers.zai(json, Instant.EPOCH)
        assertEquals(listOf("zai:604800s", "zai:limit:0"), ws.map { it.key })
        assertEquals("Limite 1", ws[1].label)
        assertNull(ws[1].length)
    }

    @Test fun zaiBadNumberUnitOrResetAreIgnored() {
        // number solo intero da 1 a 1.000.000, unit solo intero, nextResetTime solo prima dell'anno 3000:
        // altrimenti durata o reset ignoti, mai un'eccezione (ArithmeticException). Stessi casi di Windows.
        fun one(fields: String): UsageWindow =
            Parsers.zai("""{"data":{"limits":[{"type":"TOKENS_LIMIT","percentage":30,$fields}]}}""", Instant.EPOCH).single()
        assertEquals(Duration.ofHours(1_000_000), one(""""unit":3,"number":1000000""").length)
        for (bad in listOf("0", "-1", "1000001", "1000000000000000000", "1e300", "1" + "0".repeat(400), "2.5", "\"2.5\"", "true")) {
            val w = one(""""unit":3,"number":$bad""")
            assertNull(bad, w.length); assertEquals(bad, "zai:limit:0", w.key)
        }
        for (bad in listOf("3.5", "\"3.5\"", "1" + "0".repeat(30), "true")) assertNull(bad, one(""""unit":$bad,"number":5""").length)
        assertEquals(Duration.ofHours(5), one(""""unit":3.0,"number":"5"""").length)   // interi scritti come 3.0 o "5"
        val year3000 = 32_503_680_000_000L
        assertEquals(Instant.parse("3000-01-01T00:00:00Z"), one(""""unit":6,"number":1,"nextResetTime":$year3000""").resetsAt)
        for (bad in listOf("${year3000 + 1}", "100000000000000000000", "1e300", "1" + "0".repeat(400))) {
            assertNull(bad, one(""""unit":6,"number":1,"nextResetTime":$bad""").resetsAt)
        }
        // segnaposto del mese MCP solo con interi
        val ws = Parsers.zai("""{"data":{"limits":[{"type":"TIME_LIMIT","unit":5.5,"number":1,"percentage":1},
            {"type":"TOKENS_LIMIT","unit":3,"number":5,"percentage":1}]}}""", Instant.EPOCH)
        assertNull(ws.last().length)
    }

    @Test fun zaiEmptyOrRefusedIsAnError() {
        val e = assertThrows<ApiException> { Parsers.zai("""{"success":true,"data":{"limits":[]}}""", Instant.EPOCH) }
        assertEquals("z.ai non riporta limiti per questa chiave (serve il GLM Coding Plan).", e.message)
        val refused = assertThrows<ApiException> {
            Parsers.zai("""{"code":500,"msg":"no plan","success":false}""", Instant.EPOCH)
        }
        assertTrue(refused.message!!, refused.message!!.endsWith("Messaggio di z.ai: «no plan»."))
        assertEquals("Risposta di z.ai cambiata.",
            assertThrows<ApiException> { Parsers.zai("""{"data":{}}""", Instant.EPOCH) }.message)
    }

    @Test fun zaiNamesAndDiagnostics() {
        assertEquals("z.ai", PROVIDER_NAMES["zai"])
        assertEquals("zai", serviceOfUrl("https://api.z.ai/api/monitor/usage/quota/limit"))
        assertEquals("zai", serviceOfUrl("https://open.bigmodel.cn/api/monitor/usage/quota/limit"))
    }

    // ---------------- DeepSeek (mod. 14) ----------------

    /** Fixture costruita sullo schema della documentazione ufficiale («Get User Balance»): da confermare con una risposta vera. */
    private val deepseekBoth = """{"is_available":true,"balance_infos":[
        {"currency":"CNY","total_balance":"30.00","granted_balance":"0.00","topped_up_balance":"30.00"},
        {"currency":"USD","total_balance":"4.20","granted_balance":"1.20","topped_up_balance":"3.00"}]}"""

    @Test fun deepseekPrefersUsdAndSplitsToppedUpAndGranted() {
        val w = Parsers.deepseek(deepseekBoth).single()
        assertEquals("deepseek:balance", w.key)
        assertEquals("Saldo", w.label)
        assertEquals("4,20 $ (ricaricati 3,00 $ · omaggio 1,20 $)", w.note)
        assertEquals(4.2, w.amount!!, 1e-9)
        assertTrue(w.isInfo)
        assertNull(w.resetsAt)
    }

    @Test fun deepseekOnlyCnyZeroAndUnavailable() {
        assertEquals("30,00 CNY", Parsers.deepseek("""{"is_available":true,"balance_infos":[
            {"currency":"CNY","total_balance":"30.00","granted_balance":"0.00","topped_up_balance":"30.00"}]}""").single().note)
        assertEquals("0,00 $: ricarica il credito", Parsers.deepseek("""{"is_available":false,"balance_infos":[
            {"currency":"USD","total_balance":"0.00","granted_balance":"0.00","topped_up_balance":"0.00"}]}""").single().note)
        assertEquals("2,50 $ · non utilizzabile per le API", Parsers.deepseek("""{"is_available":false,"balance_infos":[
            {"currency":"USD","total_balance":"2.50","granted_balance":"0","topped_up_balance":"2.50"}]}""").single().note)
    }

    @Test fun deepseekEmptyIsAnError() {
        assertEquals("DeepSeek non riporta un saldo per questa chiave.",
            assertThrows<ApiException> { Parsers.deepseek("""{"is_available":false,"balance_infos":[]}""") }.message)
        assertEquals("Risposta di DeepSeek cambiata.", assertThrows<ApiException> { Parsers.deepseek("""{"x":1}""") }.message)
    }

    @Test fun moneyTextFormats() {
        assertEquals("4,20 $", moneyText(4.2, "USD"))
        assertEquals("30,00 CNY", moneyText(30.0, "cny"))
    }

    @Test fun lowBalanceThreshold() {
        fun bal(v: Double?) = UsageWindow("deepseek", "deepseek:balance", "Saldo", 0.0, null, null, note = "x", amount = v)
        assertTrue(isLowBalance(bal(4.99), 5.0))
        assertFalse(isLowBalance(bal(5.0), 5.0))
        assertFalse(isLowBalance(bal(null), 5.0))
    }

    @Test fun amountAndExpiresAtSurviveJson() {
        val exp = Instant.parse("2026-12-05T10:00:00Z")
        val ws = listOf(
            UsageWindow("deepseek", "deepseek:balance", "Saldo", 0.0, null, null, note = "4,20 $", amount = 4.2),
            UsageWindow("perplexity", "perplexity:expiring", "Crediti in scadenza", 0.0, null, null, note = "n", expiresAt = exp),
            UsageWindow("claude", "claude:five_hour", "Sessione 5 ore", 10.0, null, Duration.ofHours(5), amount = Double.NaN),
        )
        val back = windowsFromJson(windowsToJson(ws))
        assertEquals(4.2, back[0].amount!!, 1e-9)
        assertNull(back[0].expiresAt)
        assertEquals(exp, back[1].expiresAt)
        assertNull(back[1].amount)
        assertNull(back[2].amount)   // NaN non si salva
        assertNull(windowsFromJson("""[{"provider":"deepseek","key":"k","utilization":0,"amount":"4.2"}]""").single().amount)
    }

    @Test fun deepseekNamesAndDiagnostics() {
        assertEquals("DeepSeek", PROVIDER_NAMES["deepseek"])
        assertEquals("deepseek", serviceOfUrl("https://api.deepseek.com/user/balance"))
    }

    // ---------------- Crediti in scadenza (mod. 52) ----------------

    private val now52: Instant = Instant.parse("2026-12-03T05:00:00Z")

    private fun expiring(exp: Instant) = UsageWindow("perplexity", "perplexity:expiring", "Crediti in scadenza", 0.0, null, null,
        note = "4,20 $ scadono il 05/12", expiresAt = exp)

    @Test fun expiryAlertWithin72Hours() {
        val exp = Instant.parse("2026-12-05T10:00:00Z")   // tra 2 g 5 h
        val (alerts, notified) = expiryAlerts(listOf(expiring(exp)), now52, true, emptySet())
        val a = alerts.single()
        assertEquals("Perplexity: crediti in scadenza", a.title)
        assertEquals("4,20 $ scadono il 05/12 (tra 2 g 5 h). Usali prima che scadano.", a.text)
        assertEquals("perplexity:expiring:${exp.epochSecond}", a.key)
        assertFalse(a.critical)
        assertEquals(setOf(a.key), notified)
        // una sola volta
        assertTrue(expiryAlerts(listOf(expiring(exp)), now52.plusSeconds(900), true, notified).first.isEmpty())
    }

    @Test fun expiryAlertBoundaries() {
        assertEquals(1, expiryAlerts(listOf(expiring(now52.plus(Duration.ofHours(72)))), now52, true, emptySet()).first.size)
        assertTrue(expiryAlerts(listOf(expiring(now52.plus(Duration.ofHours(73)))), now52, true, emptySet()).first.isEmpty())
        assertTrue(expiryAlerts(listOf(expiring(now52.plus(Duration.ofHours(10)))), now52, false, emptySet()).first.isEmpty())
        assertNull(expiryAlert(expiring(now52.minusSeconds(1)), now52, emptySet()))
        // una finestra normale (non informativa) non dà mai questo avviso
        assertNull(expiryAlert(expiring(now52.plusSeconds(3600)).copy(note = null), now52, emptySet()))
    }

    @Test fun expiredKeysLeaveTheSet() {
        val old = "perplexity:expiring:${now52.minusSeconds(60).epochSecond}"
        val future = "perplexity:expiring:${now52.plus(Duration.ofDays(10)).epochSecond}"
        val (alerts, kept) = expiryAlerts(listOf(expiring(now52.minusSeconds(60))), now52, true, setOf(old, future, "rotta"))
        assertTrue(alerts.isEmpty())
        assertEquals(setOf(future), kept)
        assertEquals(setOf(future), expiryAlerts(emptyList(), now52, false, setOf(old, future)).second)   // anche da spento
    }

    @Test fun inTextFormats() {
        assertEquals("tra 1 h 30 min", inText(now52.plus(Duration.ofMinutes(90)), now52))
        assertEquals("tra 10 min", inText(now52.plus(Duration.ofMinutes(10)), now52))
        assertEquals("tra 5 h", inText(now52.plus(Duration.ofHours(5)), now52))
        assertEquals("tra 3 g", inText(now52.plus(Duration.ofDays(3)), now52))
        assertEquals("tra 2 g 5 h", inText(now52.plus(Duration.ofHours(53)).plusSeconds(59), now52))
    }

    @Test fun perplexityExpiringRowCarriesExpiry() {
        val exp = now52.plus(Duration.ofDays(2)).epochSecond
        val json = """{"credit_grants":[{"type":"recurring","amount_cents":1000},
            {"type":"promotional","amount_cents":420,"expires_at_ts":$exp}],"total_usage_cents":100}"""
        val row = Parsers.perplexity(json, now52).single { it.key == "perplexity:expiring" }
        assertEquals(Instant.ofEpochSecond(exp), row.expiresAt)
        assertTrue(row.note!!.startsWith("4,20 $ scadono il "))
        assertEquals(1, expiryAlerts(Parsers.perplexity(json, now52), now52, true, emptySet()).first.size)
    }

    // ---------------- Grok gRPC-web, parte A (mod. 53) ----------------

    private fun hex(s: String): ByteArray = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun grpcFrameWithVarintAndString() {
        val frames = grpcWebFrames(hex("00 00000008 08 96 01 12 03 61 62 63"))
        assertEquals(1, frames.size)
        assertEquals(0, frames[0].first)
        val fields = pbDecode(frames[0].second)
        assertEquals(PbField(1, PbValue.Varint(150)), fields[0])
        assertEquals(2, fields[1].number)
        assertEquals("abc", String((fields[1].value as PbValue.Bytes).b))
        assertEquals("1: 150\n2: \"abc\"", pbDump(fields))
    }

    @Test fun grpcNestedMessageAndFixedTypes() {
        // campo 3 = messaggio {1: 1}; campo 4 = fixed64 1; campo 5 = fixed32 7
        val fields = pbDecode(hex("1a 02 08 01 21 01 00 00 00 00 00 00 00 2d 07 00 00 00"))
        assertEquals("3 {\n  1: 1\n}\n4: fixed64 1\n5: fixed32 7", pbDump(fields))
    }

    @Test fun grpcTrailerFrame() {
        val trailer = "grpc-status:0\r\ngrpc-message: ok\r\n".toByteArray()
        val body = hex("80 0000") + byteArrayOf(0, trailer.size.toByte()) + trailer
        val (flag, payload) = grpcWebFrames(body).single()
        assertEquals(0x80, flag)
        assertEquals(mapOf("grpc-status" to "0", "grpc-message" to "ok"), grpcTrailers(payload))
    }

    @Test fun grpcTenByteVarintIsNegativeInt64() {
        assertEquals(PbValue.Varint(-1), pbDecode(hex("08 ff ff ff ff ff ff ff ff ff 01")).single().value)
        assertThrows<ApiException> { pbDecode(hex("08 ff ff ff ff ff ff ff ff ff ff 01")) }   // 11 byte
    }

    @Test fun grpcTruncatedAndEmptyFrames() {
        assertEquals("Risposta di Grok non leggibile.",
            assertThrows<ApiException> { grpcWebFrames(hex("00 00000008 08 96")) }.message)
        assertThrows<ApiException> { grpcWebFrames(hex("00 0000")) }
        val empty = grpcWebFrames(hex("00 00000000"))
        assertEquals(1, empty.size)
        assertEquals(0, empty[0].second.size)
        assertTrue(pbDecode(empty[0].second).isEmpty())
    }

    @Test fun pbDecodeRejectsBadInput() {
        assertThrows<ApiException> { pbDecode(hex("12 05 61 62")) }      // lunghezza oltre i byte rimasti
        assertThrows<ApiException> { pbDecode(hex("0b")) }               // tipo di filo 3 (gruppi)
        assertThrows<ApiException> { pbDecode(hex("00 01")) }            // campo 0
        assertThrows<ApiException> { pbDecode(hex("09 01 02")) }         // fixed64 troncato
    }

    @Test fun pbDumpStopsAtDepthEight() {
        var msg = hex("08 01")
        repeat(10) { msg = byteArrayOf(0x0a, msg.size.toByte()) + msg }
        val dump = pbDump(pbDecode(msg))
        assertTrue(dump, dump.lines().last { "bytes" in it }.startsWith("  ".repeat(7) + "1: bytes 0a"))
        assertEquals(7, dump.lines().count { it.trimEnd().endsWith("{") })
    }
}
