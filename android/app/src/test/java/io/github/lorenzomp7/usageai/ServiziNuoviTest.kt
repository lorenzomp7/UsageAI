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
}
