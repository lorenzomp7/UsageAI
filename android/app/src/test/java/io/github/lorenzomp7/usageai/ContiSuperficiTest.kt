package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/**
 * Quarta tornata, branch riquadro-widget (solo logica pura): scorciatoie (mod. 27), barra a segmenti (mod. 64),
 * mini-grafico (mod. 61) e più account (mod. 20 e 60).
 */
class ContiSuperficiTest {
    private val now: Instant = Instant.parse("2026-12-01T12:00:00Z")

    private fun win(provider: String, key: String, util: Double, label: String = "Settimana", note: String? = null) =
        UsageWindow(provider, "$provider:$key", label, util, null, null, note = note)

    // ---------- mod. 27: scorciatoie ----------

    @Test fun shortcutProvidersTakesTheThreeMostCritical() {
        val ws = listOf(
            win("claude", "five_hour", 40.0),
            win("claude", "seven_day", 95.0),
            win("codex", "primary", 70.0),
            win("gemini", "daily", 10.0),
            win("cursor", "month", 85.0),
            win("copilot", "premium", 20.0),
            // riga informativa al 100: non conta
            win("perplexity", "credits", 100.0, note = "3 crediti"),
        )
        assertEquals(listOf("claude", "cursor", "codex"), shortcutProviders(ws, now))
        assertEquals(listOf("claude", "cursor"), shortcutProviders(ws, now, max = 2))
        assertEquals(emptyList<String>(), shortcutProviders(ws, now, max = 0))
        assertEquals(emptyList<String>(), shortcutProviders(emptyList(), now))
        // Senza doppioni: due finestre di Claude in cima danno un solo Claude.
        assertEquals(listOf("claude", "codex"), shortcutProviders(listOf(ws[1], ws[0], ws[2]), now))
    }
    // ---------- mod. 64: barra a segmenti ----------

    private val green = 0xFF43A047.toInt()
    private val orange = 0xFFE68C14.toInt()
    private val red = 0xFFE53935.toInt()

    @Test fun liveSegmentsFollowTheThreshold() {
        assertEquals(listOf(80 to green, 10 to orange, 10 to red), liveSegments(80))
        assertEquals(listOf(90 to green, 10 to red), liveSegments(95))
        assertEquals(listOf(90 to green, 10 to red), liveSegments(90))
        assertEquals(listOf(90 to green, 10 to red), liveSegments(100))
        assertEquals(listOf(1 to green, 89 to orange, 10 to red), liveSegments(1))
        // Fuori da 1..100 si limita come la soglia salvata.
        assertEquals(liveSegments(1), liveSegments(0))
        assertEquals(liveSegments(100), liveSegments(250))
        for (t in -5..120) {
            val segs = liveSegments(t)
            assertEquals("soglia $t", 100, segs.sumOf { it.first })
            assertTrue("soglia $t", segs.all { it.first > 0 })
        }
    }

    @Test fun liveSignatureChangesWithPercentAndText() {
        val reset = now.plus(Duration.ofMinutes(65))
        val w = UsageWindow("claude", "claude:five_hour", "Sessione 5 ore", 82.0, reset, Duration.ofHours(5))
        val zone = java.time.ZoneOffset.UTC
        val base = liveSignature(w, now, zone)
        assertEquals(base, liveSignature(w.copy(), now, zone))
        assertFalse(base == liveSignature(w.copy(utilization = 83.0), now, zone))
        assertFalse(base == liveSignature(w.copy(label = "Sessione"), now, zone))
        assertFalse(base == liveSignature(w, now.plus(Duration.ofMinutes(10)), zone))
        assertTrue(base.contains("82%"))
    }
    // ---------- mod. 61: mini-grafico ----------

    @Test fun sparkSeriesNeedsThreePointsOfThePeriod() {
        val reset = now.plus(Duration.ofHours(2))
        val w = UsageWindow("claude", "claude:five_hour", "Sessione 5 ore", 63.0, reset, Duration.ofHours(5))
        val r = reset.epochSecond
        val t0 = now.minus(Duration.ofHours(2)).epochSecond
        val p1 = Punto(t0, w.key, 12.0, r)
        val p2 = Punto(t0 + 1800, w.key, 30.0, r)
        val p3 = Punto(now.epochSecond, w.key, 63.0, r)
        val old = Punto(now.minus(Duration.ofHours(4)).epochSecond, w.key, 99.0, r - 5 * 3600)   // periodo prima
        val other = Punto(t0 + 60, "codex:primary", 50.0, r)
        assertEquals(emptyList<Pair<Long, Double>>(), sparkSeries(listOf(p1, p2, old, other), w, now))
        // In disordine nel file: si ordinano per tempo.
        val series = sparkSeries(listOf(p3, old, p1, other, p2), w, now)
        assertEquals(listOf(t0 to 12.0, t0 + 1800 to 30.0, now.epochSecond to 63.0), series)
        // Range: dall'inizio del periodo (reset − durata) ad adesso.
        assertEquals(Pair(reset.minus(Duration.ofHours(5)).epochSecond, now.epochSecond), sparkRange(series, w, now))
        assertEquals("Andamento del periodo: da 12% a 63%", sparkDescription(series))
        // Senza durata: dal primo all'ultimo punto (ultimi 30 giorni).
        val noLen = w.copy(length = null)
        val s2 = sparkSeries(listOf(p1, p2, p3), noLen, now)
        assertEquals(3, s2.size)
        assertEquals(Pair(t0, now.epochSecond), sparkRange(s2, noLen, now))
        assertEquals(Pair(now.epochSecond, now.epochSecond), sparkRange(emptyList(), noLen, now))
        assertEquals("Andamento del periodo: da 13% a 64%",
            sparkDescription(listOf(1L to 12.5, 2L to 40.0, 3L to 63.5)))
    }
    // ---------- mod. 20: più account ----------

    private val lavoro = ExtraAccount("claude", 2, "Lavoro")
    private val main5h = win("claude", "five_hour", 40.0, label = "Sessione 5 ore")
    private val acc5h = accountWindows(listOf(main5h.copy(utilization = 70.0)), lavoro).single()

    @Test fun accountKeysAndOwners() {
        assertEquals("claude:@2", accountId("claude", 2))
        assertEquals("claude:@2:five_hour", accountWindowKey("claude:five_hour", 2))
        assertEquals("codex:@2:primary:extra", accountWindowKey("codex:primary:extra", 2))
        assertEquals("claude:@2:five_hour", acc5h.key)
        assertEquals("Lavoro · Sessione 5 ore", acc5h.label)
        assertEquals("claude", acc5h.provider)   // nomi, gruppi, storico e avvisi restano del servizio
        assertEquals("Claude · Lavoro · Sessione 5 ore", acc5h.fullLabel)
        assertEquals("claude", windowOwner(main5h))
        assertEquals("claude:@2", windowOwner(acc5h))
        assertTrue(ownsWindow("claude", main5h))
        assertFalse(ownsWindow("claude", acc5h))
        assertTrue(ownsWindow("claude:@2", acc5h))
        assertFalse(ownsWindow("claude:@2", main5h))
        // Chiavi strane: restano del servizio.
        assertEquals("claude", windowOwner(win("claude", "@x:five_hour", 1.0)))
        assertEquals("claude", windowOwner(win("claude", "@9:five_hour", 1.0)))
        assertEquals("claude", windowOwner(UsageWindow("claude", "codex:@2:primary", "x", 1.0, null, null)))
    }

    @Test fun accountIdsAndScopes() {
        assertTrue(isAccountId("claude:@2"))
        assertFalse(isAccountId("claude"))
        assertFalse(isAccountId("claude:@1"))
        assertFalse(isAccountId("claude:@02"))
        assertFalse(isAccountId(":@2"))
        assertFalse(isAccountId("a:b:@2"))
        assertFalse(isAccountId("claude:@${MAX_ACCOUNTS + 1}"))
        assertEquals("claude", accountBase("claude:@2"))
        assertEquals("claude", accountBase("claude"))
        assertEquals("claude", scopedKey("claude", null))
        assertEquals("claude:@2", scopedKey("claude", "@2"))
        // Le chiavi della cache e del token di un account non coincidono con quelle del principale.
        assertEquals(accountId("claude", 2), scopedKey("claude", "@2"))
        assertFalse("cache_${scopedKey("claude", "@2")}_org".startsWith("cache_claude_"))
    }

    @Test fun decodeAccountsDropsInvalidEntries() {
        val ok = listOf(lavoro, ExtraAccount("codex", 2, "Casa"))
        assertEquals(ok, decodeAccounts(encodeAccounts(ok)))
        assertEquals(emptyList<ExtraAccount>(), decodeAccounts(null))
        assertEquals(emptyList<ExtraAccount>(), decodeAccounts(""))
        val messy = listOf(
            "claude:@2=Lavoro",
            "nessuno:@2=X",          // servizio ignoto
            "codex:@4=Troppi",       // numero fuori
            "codex:@1=Uno",          // il principale non è un account in più
            "codex:@2=",             // nome vuoto
            "codex:@2=A:B",          // «:» nel nome
            "codex:@2= spazi",       // spazi ai lati
            "codex:@2=${"x".repeat(21)}",
            "claude:@2=Doppione",    // stesso id
            "rotto",
            "codex:@2=Casa",
        ).joinToString(";")
        assertEquals(ok, decodeAccounts(messy))
        assertTrue(ExtraAccount.validName("Lavoro 2"))
        assertTrue(ExtraAccount.validName("x".repeat(20)))
        for (bad in listOf("", " ", "a;b", "a,b", "a=b", "a:b", " a", "a\nb", "x".repeat(21))) {
            assertFalse(bad, ExtraAccount.validName(bad))
        }
    }

    @Test fun nextAccountNumberStopsAtTheMaximum() {
        assertEquals(2, nextAccountNumber(emptyList(), "claude"))
        assertEquals(2, nextAccountNumber(listOf(ExtraAccount("codex", 2, "Casa")), "claude"))
        val full = (2..MAX_ACCOUNTS).map { ExtraAccount("claude", it, "A$it") }
        assertNull(nextAccountNumber(full, "claude"))
        // Tolto il 2, torna libero il 2.
        assertEquals(2, nextAccountNumber(full.filter { it.n != 2 }, "claude"))
    }

    @Test fun forgetLastUtilOfAnAccountKeepsTheMain() {
        val state = mapOf(
            "claude:five_hour" to WindowState(lastUtil = 40.0),
            "claude:@2:five_hour" to WindowState(lastUtil = 70.0),
            "codex:primary" to WindowState(lastUtil = 10.0),
        )
        val after = forgetLastUtil(state, "claude:@2")
        assertEquals(40.0, after["claude:five_hour"]?.lastUtil)
        assertNull(after["claude:@2:five_hour"]?.lastUtil)
        assertEquals(10.0, after["codex:primary"]?.lastUtil)
    }
    // ---------- mod. 60: fino a 3 account e scelta dell'account nel widget ----------

    @Test fun upToThreeAccountsPerService() {
        assertEquals(3, MAX_ACCOUNTS)
        val two = ExtraAccount("claude", 2, "Lavoro")
        val three = ExtraAccount("claude", 3, "Cliente")
        assertEquals(2, nextAccountNumber(emptyList(), "claude"))
        assertEquals(3, nextAccountNumber(listOf(two), "claude"))
        assertNull(nextAccountNumber(listOf(two, three), "claude"))
        assertTrue(isAccountId("claude:@3"))
        assertFalse(isAccountId("claude:@4"))
        assertEquals(listOf(two, three), decodeAccounts(encodeAccounts(listOf(two, three))))
        // Stesso nome nello stesso servizio: vince il primo.
        assertEquals(listOf(two), decodeAccounts("claude:@2=Lavoro;claude:@3=lavoro"))
    }

    @Test fun multiWidgetCanShowAnAccount() {
        val spec = decodeMultiSpec("look=bar;auto=0;count=1;services=claude:@2,codex,claude:@9,nessuno:@2")
        assertFalse(spec.auto)
        assertEquals(listOf("claude:@2", "codex"), spec.services)
        assertEquals(spec, decodeMultiSpec(encodeMultiSpec(spec)))

        val main70 = win("claude", "seven_day", 70.0)
        val acc = accountWindows(listOf(win("claude", "five_hour", 30.0, label = "Sessione 5 ore"),
            win("claude", "seven_day", 90.0)), lavoro)
        val codex = win("codex", "primary", 50.0)
        val windows = listOf(main70) + acc + codex
        val names = mapOf("claude" to "Claude", "claude:@2" to "Claude · Lavoro", "codex" to "ChatGPT/Codex")
        val active = setOf("claude", "claude:@2", "codex")

        val chosen = multiSlots(MultiSpec(auto = false, services = listOf("claude:@2", "claude", "codex")), windows, active, now, names)
        assertEquals(listOf("claude:@2", "claude", "codex"), chosen.map { it.provider })
        assertEquals(acc[1], chosen[0].window)        // la più critica dell'account (90%)
        assertEquals(main70, chosen[1].window)        // il servizio scelto: solo il principale (non il 90% dell'account)
        assertEquals("Claude · Lavoro", slotCaption(chosen[0], now).first)
        assertEquals("Claude", slotCaption(chosen[1], now).first)

        // Account spento o tolto: «servizio spento», con il nome se noto.
        val off = multiSlots(MultiSpec(auto = false, services = listOf("claude:@2")), windows, setOf("claude"), now, names)
        assertEquals(MultiSlot("claude:@2", null, "servizio spento", "Claude · Lavoro"), off.single())
        // Senza nomi passati il posto resta com'era (compatibile con i widget già configurati).
        assertEquals(MultiSlot("codex", codex, null), multiSlots(MultiSpec(auto = false, services = listOf("codex")),
            windows, active, now).single())
        // Nome da names in slotCaption, poi PROVIDER_NAMES, poi l'id.
        assertEquals("Claude · Lavoro", slotCaption(MultiSlot("claude:@2", null, "nessun dato"), now, names = names).first)
        assertEquals("claude:@2", slotCaption(MultiSlot("claude:@2", null, "nessun dato"), now).first)

        // Più critici in automatico: resta la più critica di tutto il servizio (account compresi).
        val auto = multiSlots(MultiSpec(auto = true, count = 3), windows, active, now, names)
        assertEquals(listOf(acc[1], codex), auto.map { it.window })
    }
}
