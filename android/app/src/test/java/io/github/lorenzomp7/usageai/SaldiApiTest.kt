package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Mod. 47: saldi prepagati di Moonshot, xAI, DeepInfra e fal. Stessi casi di windows/tests/test_saldi_api.py.
 * Le fixture sono costruite sulla forma dei plugin di CodexBar: da confermare con una registrazione vera.
 */
class SaldiApiTest {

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

    // ---------------- Moonshot ----------------

    @Test fun moonshotTargetChoosesHostFromPrefix() {
        assertEquals("https://api.moonshot.ai/v1/users/me/balance" to "sk-abc", moonshotTarget("sk-abc"))
        assertEquals("https://api.moonshot.cn/v1/users/me/balance" to "sk-abc", moonshotTarget(" CN: sk-abc "))
    }

    @Test fun moonshotFixtureAndDebt() {
        val w = moonshotBalance(fixture("moonshot/balance.costruita.json"), "USD")
        assertEquals("moonshot:balance", w.key)
        assertEquals("Saldo", w.label)
        assertTrue(w.isInfo)
        assertEquals(4.2, w.amount!!, 1e-9)
        assertEquals("4,20 $ (contanti 3,00 $ · buoni 1,20 $)", w.note)
        val d = moonshotBalance(fixture("moonshot/balance-debito.costruita.json"), "CNY")
        assertEquals("50,00 CNY · debito 1,00 CNY", d.note)
        val zero = moonshotBalance("""{"code":0,"scode":"0x0","status":true,"data":{"available_balance":0,""" +
            """"voucher_balance":0,"cash_balance":0}}""", "USD")
        assertEquals("0,00 $: ricarica il credito", zero.note)
    }

    @Test fun moonshotChangedAndErrorCode() {
        for (bad in listOf("{}", "[]", """{"code":0,"scode":"","status":true}""",
            """{"code":0,"scode":"","status":true,"data":{"available_balance":"4","voucher_balance":0,"cash_balance":0}}""",
            """{"code":0,"scode":"","status":true,"data":{"available_balance":4,"cash_balance":0}}""",
            """{"code":true,"scode":"","status":true,"data":{"available_balance":4,"voucher_balance":0,"cash_balance":0}}""")) {
            val e = assertThrows<ApiException> { moonshotBalance(bad, "USD") }
            assertEquals("Risposta di Moonshot (API) cambiata.", e.message)
            assertTrue(e.formatChanged)
        }
        val e = assertThrows<ApiException> {
            moonshotBalance("""{"code":5,"scode":"0x5","status":false,"data":{"available_balance":4,""" +
                """"voucher_balance":0,"cash_balance":4}}""", "USD")
        }
        assertEquals("Moonshot (API) non ha dato il saldo questa volta.", e.message)
    }

    // ---------------- xAI ----------------

    @Test fun xaiPartsShape() {
        assertEquals("team" to "key", xaiParts("team key"))
        assertEquals("team-1" to "chiave-gestione", xaiParts(" team-1\nchiave-gestione "))
        assertNull(xaiParts("solochiave"))
        assertNull(xaiParts("a b c"))
        assertNull(xaiParts("te/am key"))
        assertNull(xaiParts(".. key"))
    }

    @Test fun xaiBalanceFromInvertedCents() {
        val w = xaiBalance(fixture("xai/prepaid-balance.costruita.json"))
        assertEquals("10,00 $", w.note)
        assertEquals(10.0, w.amount!!, 1e-9)
        assertEquals("xai:balance", w.key)
        assertEquals(3.33, xaiBalance("""{"total":{"val":"-333"}}""").amount!!, 1e-9)
        assertEquals("0,00 $: ricarica il credito", xaiBalance("""{"total":{"val":"0"}}""").note)
        val debt = xaiBalance("""{"total":{"val":"2500"}}""")
        assertEquals(-25.0, debt.amount!!, 1e-9)
        assertEquals("-25,00 $: ricarica il credito", debt.note)
        val huge = "9".repeat(400)   // centinaia di cifre: toDouble dà infinito, rifiutato
        for (bad in listOf("""{"total":{"val":"n/a"}}""", """{"total":{"val":-1000}}""", """{"total":{}}""", "{}", "[]",
                           """{"total":{"val":"-$huge"}}""")) {
            val e = assertThrows<ApiException> { xaiBalance(bad) }
            assertEquals("Risposta di xAI (API) cambiata.", e.message)
        }
    }

    // ---------------- DeepInfra ----------------

    @Test fun deepInfraBalanceAvailableOwedSuspended() {
        val w = deepInfraBalance(fixture("deepinfra/checklist.costruita.json"))
        assertEquals("10,00 $", w.note)
        assertEquals(10.0, w.amount!!, 1e-9)
        val s = deepInfraBalance(fixture("deepinfra/checklist-sospeso.costruita.json"))
        assertEquals("0,00 $ · 2,00 $ da pagare · sospeso: Payment review", s.note)
        assertEquals(0.0, s.amount!!, 1e-9)
        assertEquals("0,00 $: ricarica il credito", deepInfraBalance("""{"stripe_balance":0,"recent":-1}""").note)
        assertEquals("4,00 $ · sospeso", deepInfraBalance("""{"stripe_balance":-5,"recent":1,"suspended":true}""").note)
        for (bad in listOf("""{"stripe_balance":"5","recent":1}""", """{"recent":1}""", """{"stripe_balance":-5}""", "[]")) {
            val e = assertThrows<ApiException> { deepInfraBalance(bad) }
            assertEquals("Risposta di DeepInfra cambiata.", e.message)
        }
    }

    // ---------------- fal ----------------

    @Test fun falBalanceStringNumberCurrency() {
        val w = falBalance(fixture("fal/billing.costruita.json"))
        assertEquals("4,20 $", w.note)
        assertEquals(4.2, w.amount!!, 1e-9)
        assertEquals("fal:balance", w.key)
        assertEquals("7,00 EUR", falBalance("""{"credits":{"current_balance":7,"currency":"EUR"}}""").note)
        assertEquals("3,00 $", falBalance("""{"credits":{"current_balance":3,"currency":"usd-ish"}}""").note)
        assertEquals(12.75, falBalance("""{"credits":{"current_balance":" 12.75 "}}""").amount!!, 1e-9)
        val missing = assertThrows<ApiException> { falBalance(fixture("fal/billing-senza-credits.costruita.json")) }
        assertEquals("fal non ha dato il saldo questa volta.", missing.message)
        val huge = "9".repeat(400)   // centinaia di cifre: toDouble dà infinito, rifiutato
        for (raw in listOf("null", "\"abc\"", "[1]", "true", "\"1e3\"", "\"$huge\"", "\"-$huge\"")) {
            val e = assertThrows<ApiException> { falBalance("""{"credits":{"current_balance":$raw}}""") }
            assertEquals("Risposta di fal cambiata.", e.message)
        }
    }

    @Test fun lowBalanceOnTheRow() {
        val w = falBalance(fixture("fal/billing.costruita.json"))
        assertTrue(isLowBalance(w, 5.0))
        assertFalse(isLowBalance(w, 4.0))
        assertFalse(isLowBalance(deepInfraBalance(fixture("deepinfra/checklist.costruita.json")), 5.0))
    }

    // ---------------- nomi e diagnosi ----------------

    @Test fun namesAndDiagnosis() {
        assertEquals("Moonshot (API)", PROVIDER_NAMES["moonshot"])
        assertEquals("xAI (API)", PROVIDER_NAMES["xai"])
        assertEquals("DeepInfra", PROVIDER_NAMES["deepinfra"])
        assertEquals("fal", PROVIDER_NAMES["fal"])
        assertEquals("xai", serviceOfUrl("https://management-api.x.ai/v1/billing/teams/t/prepaid/balance"))
        assertEquals("grok", serviceOfUrl("https://api.x.ai/v1/x"))
        assertEquals("moonshot", serviceOfUrl("https://api.moonshot.ai/v1/users/me/balance"))
        assertEquals("kimi", serviceOfUrl("https://api.kimi.com/coding/v1/usages"))
        assertEquals("deepinfra", serviceOfUrl("https://api.deepinfra.com/payment/checklist"))
        assertEquals("fal", serviceOfUrl("https://api.fal.ai/v1/account/billing"))
    }
}
