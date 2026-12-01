package io.github.lorenzomp7.usageai

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Mod. 53, parte B: Grok oltre ai crediti della CLI (reset dei limiti, uso per prodotto, saldo acquistato, percentuale
 * da grok.com). Stessi casi di windows/tests/test_grok_web.py, tranne quelli del servizio (GrokService usa Http, che
 * ha bisogno di Android: lì provano i test di Windows e la prova a mano). Fixture dai test di CodexBar (MIT, a26ca57);
 * le «costruita» vanno confermate con una registrazione vera.
 */
class GrokWebTest {

    private fun fixtureFile(path: String): File =
        listOf(File("../../fixtures/$path"), File("../fixtures/$path"), File("fixtures/$path")).first { it.exists() }

    private fun fixture(path: String): String = fixtureFile(path).readText()

    /** Fixture .hex: righe con # = commenti, gli spazi non contano. */
    private fun hexFixture(path: String): ByteArray = hex(
        fixture(path).lines().filterNot { it.trimStart().startsWith("#") }.joinToString(""))

    private fun hex(s: String): ByteArray {
        val h = s.filterNot { it.isWhitespace() }
        return ByteArray(h.length / 2) { h.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }

    private fun hexOf(b: ByteArray): String = b.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }

    private fun ts(s: Long): Instant = Instant.ofEpochSecond(s)

    private fun frame(msg: ByteArray): ByteArray =
        byteArrayOf(0, (msg.size ushr 24).toByte(), (msg.size ushr 16).toByte(), (msg.size ushr 8).toByte(), msg.size.toByte()) + msg

    private fun trailer(text: String): ByteArray {
        val b = text.toByteArray()
        return byteArrayOf(0x80.toByte(), 0, 0, 0, b.size.toByte()) + b
    }

    private fun f32(v: Float): ByteArray {
        val bits = java.lang.Float.floatToRawIntBits(v)
        return ByteArray(4) { ((bits ushr (8 * it)) and 0xFF).toByte() }
    }

    private fun timestampMsg(sec: Long): ByteArray = pbEncode(listOf(PbField(1, PbValue.Varint(sec))))

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
        try { block() } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        fail("doveva lanciare ${T::class.simpleName}")
        throw IllegalStateException()
    }

    private val resets = "grok/remaining-resets.GrokRemainingResetsFetcherTests_swift.hex"
    private val resetsEmpty = "grok/remaining-resets-vuota.GrokRemainingResetsFetcherTests_swift.hex"
    private val config = "grok/credits-config.GrokWebBillingProductUsageTests_swift.hex"
    private val configRaw = "grok/credits-config-grezza.GrokWebBillingFetcherTests_swift.hex"
    private val configZero = "grok/credits-config-zero.GrokWebBillingFetcherTests_swift.hex"
    private val configNoPeriod = "grok/credits-config-senza-periodo.GrokWebBillingFetcherTests_swift.hex"
    private val cliProducts = "grok/cli-billing-prodotti.GrokProductUsageTests_swift.json"
    private val cliPeriodOnly = "grok/cli-billing-solo-periodo.costruita.json"
    private val cliBalance = "grok/cli-billing-saldo.costruita.json"

    private fun extra(configJson: String): GrokProxyExtra = grokProxyExtra("{\"config\":$configJson}")

    // ---------------- richieste ----------------

    @Test fun requestBodiesAndHeaders() {
        assertEquals("00 00 00 00 00", hexOf(GROK_RESETS_BODY))
        assertArrayEquals(byteArrayOf(0, 0, 0, 0, 2) + pbEncode(listOf(PbField(1, PbValue.Varint(0)))), GROK_CREDITS_CONFIG_BODY)
        assertEquals("00 00 00 00 02 08 00", hexOf(GROK_CREDITS_CONFIG_BODY))
        val h = grokWebHeaders("t")
        assertFalse(h.keys.any { it.equals("cookie", ignoreCase = true) })
        assertEquals("Bearer t", h["Authorization"])
        assertEquals("1", h["x-grpc-web"])
        assertEquals("application/grpc-web+proto", h["Content-Type"])
        assertEquals("https://grok.com", h["Origin"])
        assertFalse(h.containsKey("User-Agent"))
    }

    // ---------------- reset dei limiti ----------------

    @Test fun resetsFromFixture() {
        val exp = grokResetExpiries(hexFixture(resets), ts(1_787_647_576))
        assertEquals(listOf(ts(1_789_238_940)), exp)
        val w = grokResetsWindow(exp, ZoneOffset.UTC)!!
        assertEquals("grok:resets", w.key)
        assertEquals("Reset dei limiti disponibili", w.label)
        assertEquals("1 (il primo scade il 12/09)", w.note)
        assertEquals(ts(1_789_238_940), w.expiresAt)
        assertFalse(w.note!!.contains("restok"))
        assertTrue(w.isInfo)
        assertEquals("1 (il primo scade il 12/09)", grokResetsWindow(exp, ZoneId.of("Europe/Rome"))!!.note)
    }

    @Test fun resetsExpiredOrEmptyGiveNoRow() {
        assertEquals(emptyList<Instant>(), grokResetExpiries(hexFixture(resets), ts(1_789_238_941)))
        assertNull(grokResetsWindow(emptyList()))
        assertEquals(emptyList<Instant>(), grokResetExpiries(hexFixture(resetsEmpty), ts(1_787_647_576)))
    }

    @Test fun resetsMalformedAreErrors() {
        for (body in listOf("<html>upstream error</html>".toByteArray(), hex("00 00 00 00 04 52"), hex("00 00 00 00 02 08 01"))) {
            assertThrows<ApiException> { grokResetExpiries(body, ts(1_787_647_576)) }
        }
    }

    @Test fun resetsTrailerErrorAndBadSeconds() {
        assertThrows<ApiException> { grokResetExpiries(hex("00 00 00 00 00") + trailer("grpc-status:16\r\n"), ts(1_787_647_576)) }
        // secondi fuori campo (1 000): il reset si scarta, niente errore
        val bad = pbEncode(listOf(PbField(10, PbValue.Bytes("r".toByteArray())), PbField(30, PbValue.Bytes(timestampMsg(1_000)))))
        assertEquals(emptyList<Instant>(), grokResetExpiries(frame(pbEncode(listOf(PbField(10, PbValue.Bytes(bad))))), ts(1_787_647_576)))
        // id vuoto: scartato
        val noId = pbEncode(listOf(PbField(10, PbValue.Bytes(ByteArray(0))), PbField(30, PbValue.Bytes(timestampMsg(1_789_238_940)))))
        assertEquals(emptyList<Instant>(), grokResetExpiries(frame(pbEncode(listOf(PbField(10, PbValue.Bytes(noId))))), ts(1_787_647_576)))
    }

    @Test fun twoResetsCountAndFirst() {
        fun rec(sec: Long) = PbField(10, PbValue.Bytes(pbEncode(listOf(
            PbField(10, PbValue.Bytes("x".toByteArray())), PbField(30, PbValue.Bytes(timestampMsg(sec)))))))
        val body = frame(pbEncode(listOf(rec(1_789_500_000), rec(1_789_238_940))))
        val exp = grokResetExpiries(body, ts(1_787_647_576))
        assertEquals(listOf(ts(1_789_238_940), ts(1_789_500_000)), exp)
        assertEquals("2 (il primo scade il 12/09)", grokResetsWindow(exp, ZoneOffset.UTC)!!.note)
    }

    @Test fun resetsRowEntersExpiryAlert() {
        val exp = ts(1_789_238_940)
        val w = grokResetsWindow(listOf(exp), ZoneOffset.UTC)!!
        val now = exp.minus(Duration.ofHours(70))
        val (alerts, _) = expiryAlerts(listOf(w), now, true, emptySet())
        assertEquals(listOf("Grok: reset dei limiti disponibili"), alerts.map { it.title })
        assertEquals("1 (il primo scade il 12/09) (tra 2 g 22 h). Usali prima che scadano.", alerts[0].text)
        assertTrue(expiryAlerts(listOf(w), now, false, emptySet()).first.isEmpty())
    }

    // ---------------- uso per prodotto e saldo ----------------

    @Test fun productsFromFixture() {
        val e = grokProxyExtra(fixture(cliProducts))
        assertFalse(e.percentMissing)
        assertFalse(e.hasPeriod)
        assertNull(e.prepaid)
        val p = e.products!!
        assertEquals("grok:prodotti", p.key)
        assertEquals("Uso per prodotto", p.label)
        assertEquals("App Grok 4% · Grok Build 2%", p.note)
    }

    @Test fun productsRejected() {
        for (c in listOf(
            """{"creditUsagePercent":6,"productUsage":[{"product":"GrokChat","usagePercent":4},{"product":"GrokBuild","usagePercent":3.1}]}""",
            """{"creditUsagePercent":6,"productUsage":[{"product":"GrokChat","usagePercent":6},{"product":"GrokBuild","usagePercent":-1}]}""",
            """{"creditUsagePercent":6,"productUsage":[{"usagePercent":6}]}""",
            """{"creditUsagePercent":6,"productUsage":[{"product":"GrokChat","usagePercent":"6"}]}""",
            """{"creditUsagePercent":6,"productUsage":{"product":"GrokChat","usagePercent":6}}""",
            """{"productUsage":[{"product":"GrokChat","usagePercent":6}]}""",
            """{"creditUsagePercent":0,"productUsage":[{"product":"GrokChat","usagePercent":0}]}""",
            """{"creditUsagePercent":6,"productUsage":[]}""",
        )) assertNull(c, extra(c).products)
    }

    @Test fun productsToleranceIsOnePointInclusive() {
        val ok = extra("""{"creditUsagePercent":6,"productUsage":[{"product":"GrokChat","usagePercent":4},{"product":"GrokBuild","usagePercent":3}]}""")
        assertEquals("App Grok 4% · Grok Build 3%", ok.products!!.note)
    }

    @Test fun productsLabelsAndDecimals() {
        val w = extra("""{"creditUsagePercent":1.71,"productUsage":[{"product":"GrokVoice","usagePercent":1.21},""" +
            """{"product":"GrokImagine","usagePercent":0.5},{"product":"GrokAppBuilder","usagePercent":0}]}""").products!!
        assertEquals("Grok Voice 1,2% · Imagine 0,5%", w.note)
        assertEquals("Grok Voice", grokProductLabel("GrokVoice"))
        assertEquals("App Builder", grokProductLabel("GrokAppBuilder"))
        assertTrue(grokProductLabel("UnProdottoConUnNomeMoltoLungo").length <= 20)
        assertEquals("4%", grokShareText(4.0))
        assertEquals("4%", grokShareText(3.96))
        assertEquals("1,2%", grokShareText(1.21))
    }

    @Test fun prepaidBalance() {
        fun note(v: String): Pair<String?, Double?>? = extra("""{"prepaidBalance":$v}""").prepaid?.let { it.note to it.amount }
        assertEquals("14,46 $" to 14.46, note("""{"val":1446}"""))
        assertEquals("14,46 $" to 14.46, note("""{"val":"1446"}"""))
        assertEquals("0,00 $" to 0.0, note("""{"val":0}"""))   // importo scritto: riga anche a zero
        assertEquals("0,00 $" to 0.0, note("""{"val":"0"}"""))
        assertTrue(isLowBalance(extra("""{"prepaidBalance":{"val":0}}""").prepaid!!, 5.0))   // e vale la soglia
        for (bad in listOf("{}", """{"val":-5}""", """{"val":null}""", """{"val":"x"}""", "null", "1446", """{"val":true}""",
            """{"val":1.5}""", """{"x":1}""")) assertNull(bad, note(bad))
        val w = extra("""{"prepaidBalance":{"val":1446}}""").prepaid!!
        assertEquals("grok:prepaid", w.key)
        assertEquals("Saldo acquistato", w.label)
        assertTrue(isLowBalance(w, 20.0))
        assertFalse(isLowBalance(w, 10.0))
    }

    @Test fun negativeMonthlyLimitIsNoCap() {
        // come Parsers.grok: un tetto negativo (o zero) non dà una percentuale, né lì né in grokProxyExtra
        for (cap in listOf("-2000", "0", "\"-2000\"")) {
            val cfg = """{"monthlyLimit":{"val":$cap},"used":{"val":500}}"""
            assertTrue(cap, extra(cfg).percentMissing)
            assertThrows<ApiException> { Parsers.grok("{\"config\":$cfg}") }
            assertEquals(6.0, Parsers.grok("{\"config\":$cfg}", 6.0).single().utilization, 0.0)
            val both = cfg.dropLast(1) + ""","onDemandCap":{"val":2000},"onDemandUsed":{"val":500}}"""
            assertEquals(25.0, Parsers.grok("{\"config\":$both}").single().utilization, 0.0)
            assertFalse(extra(both).percentMissing)
        }
    }

    @Test fun proxyExtraNeverThrows() {
        for (j in listOf("", "x", "null", "[]", """{"config":null}""", """{"config":[]}""", "{}", "<html>")) {
            assertEquals(GrokProxyExtra(false, false, null, null), grokProxyExtra(j))
        }
    }

    // ---------------- ripiego GetGrokCreditsConfig ----------------

    @Test fun percentMissingAndPeriod() {
        val p = grokProxyExtra(fixture(cliPeriodOnly))
        assertTrue(p.percentMissing && p.hasPeriod)
        val b = grokProxyExtra(fixture(cliBalance))
        assertFalse(b.percentMissing)
        assertTrue(b.hasPeriod)
        assertEquals("14,46 $", b.prepaid!!.note)
        extra("""{"billingPeriodEnd":"2026-12-01T00:00:00Z"}""").let { assertTrue(it.percentMissing && it.hasPeriod) }
        extra("""{"onDemandCap":{"val":2000},"onDemandUsed":{"val":500}}""").let { assertFalse(it.percentMissing || it.hasPeriod) }
        extra("{}").let { assertTrue(it.percentMissing); assertFalse(it.hasPeriod) }
    }

    @Test fun creditsConfigPercentFixtures() {
        assertEquals(6.0, grokCreditsConfigPercent(hexFixture(config), ts(1_790_456_400))!!, 0.0)
        assertEquals(1.222000002861023, grokCreditsConfigPercent(hexFixture(configRaw), ts(1_780_000_000))!!, 0.0)
        assertEquals(0.0, grokCreditsConfigPercent(hexFixture(configZero), ts(1_781_000_000))!!, 0.0)
        assertNull(grokCreditsConfigPercent(hexFixture(configZero), ts(1_790_000_000)))   // periodo finito
        assertNull(grokCreditsConfigPercent(hexFixture(configNoPeriod), ts(1_768_000_000)))
    }

    /** La fixture dello «zero implicito» con altri campi nella config, rifatta in frame con il trailer. */
    private fun zeroWith(vararg extraFields: PbField): ByteArray {
        val body = hexFixture(configZero)
        val n = ((body[1].toInt() and 0xFF) shl 24) or ((body[2].toInt() and 0xFF) shl 16) or
            ((body[3].toInt() and 0xFF) shl 8) or (body[4].toInt() and 0xFF)
        val wrapped = (pbDecode(body.copyOfRange(5, 5 + n)).first().value as PbValue.Bytes).b
        val config = pbDecode(wrapped) + extraFields
        return frame(pbEncode(listOf(PbField(1, PbValue.Bytes(pbEncode(config)))))) + body.copyOfRange(5 + n, body.size)
    }

    /** [inner] chiuso in [depth] messaggi: nested(1, x) = 11 { x }. */
    private fun nested(depth: Int, inner: PbField): PbField {
        var f = inner
        for (i in 0 until depth) f = PbField(if (i == depth - 1) 11 else 1, PbValue.Bytes(pbEncode(listOf(f))))
        return f
    }

    @Test fun implicitZeroRefusedWithFixed32InAnySubmessage() {
        val now = ts(1_781_000_000)
        val five = PbField(1, PbValue.Fixed32(java.lang.Float.floatToRawIntBits(5f)))
        assertArrayEquals(hexFixture(configZero), zeroWith())   // la fixture rifatta è identica
        assertEquals(0.0, grokCreditsConfigPercent(zeroWith(), now)!!, 0.0)
        assertNull(grokCreditsConfigPercent(zeroWith(nested(1, five)), now))   // 11 {1: fixed32 5.0}
        assertNull(grokCreditsConfigPercent(zeroWith(nested(4, five)), now))   // 4 livelli sotto la config
        assertEquals(0.0, grokCreditsConfigPercent(zeroWith(nested(5, five)), now)!!, 0.0)   // oltre il limite
        // byte che non sono un messaggio (una stringa) non bloccano lo zero
        assertEquals(0.0, grokCreditsConfigPercent(zeroWith(PbField(9, PbValue.Bytes("hello".toByteArray()))), now)!!, 0.0)
        assertEquals(0.0, grokCreditsConfigPercent(zeroWith(PbField(9, PbValue.Varint(3))), now)!!, 0.0)
        assertTrue(grokHasFixed32(listOf(nested(2, five))))
        assertFalse(grokHasFixed32(listOf(PbField(9, PbValue.Bytes(byteArrayOf(0x0d))))))   // fixed32 tronco = non messaggio
    }

    @Test fun creditsConfigPercentEdgeCases() {
        val now = ts(1_790_000_000)
        val v = pbEncode(listOf(PbField(2, PbValue.Varint(1_800_000_001))))
        assertNull(grokCreditsConfigPercent(hex("00 00 00 00 0a"), now))
        assertNull(grokCreditsConfigPercent(v, now))
        assertEquals(42.0, grokCreditsConfigPercent(byteArrayOf(0x0d) + f32(42f) + v, now)!!, 0.0)
        assertNull(grokCreditsConfigPercent(byteArrayOf(0x0d) + f32(Float.NaN), now))
        assertNull(grokCreditsConfigPercent(byteArrayOf(0x0d) + f32(120f), now))
        val good = hexFixture(config)
        assertNotNull(grokCreditsConfigPercent(good, ts(1_790_456_400)))
        assertNull(grokCreditsConfigPercent(good.copyOfRange(0, good.size - 20) + trailer("grpc-status:7\r\n"), ts(1_790_456_400)))
    }

    // ---------------- Parsers.grok con la percentuale da grok.com ----------------

    @Test fun parsersGrokUsesWebPercentOnlyWhenMissing() {
        val periodOnly = fixture(cliPeriodOnly)
        assertThrows<ApiException> { Parsers.grok(periodOnly) }
        val w = Parsers.grok(periodOnly, 6.0).single()
        assertEquals(6.0, w.utilization, 0.0)
        assertEquals("Crediti · Settimana", w.label)
        assertEquals(Instant.parse("2026-09-27T18:42:45Z"), w.resetsAt)
        assertEquals(29.0, Parsers.grok(fixture(cliBalance), 6.0).single().utilization, 0.0)   // la CLI vince
    }
}
