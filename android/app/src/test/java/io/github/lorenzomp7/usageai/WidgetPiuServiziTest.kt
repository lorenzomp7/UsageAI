package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Mod. 63, 62 e 24: widget «il più critico», widget con più servizi ed elenco (solo logica pura).
 * Le finestre non hanno durata: così l'ordine dipende solo dalla percentuale e i test valgono sia con il
 * Critical.kt di oggi sia con quello del branch previsione (che usa anche la previsione).
 */
class WidgetPiuServiziTest {
    private val now: Instant = Instant.parse("2026-09-09T12:00:00Z")   // mercoledì
    private val utc: ZoneId = ZoneOffset.UTC

    private fun win(provider: String, key: String, util: Double, resetsAt: Instant? = null, label: String = "Settimana") =
        UsageWindow(provider, "$provider:$key", label, util, resetsAt, null)

    // ---------- mod. 63: 2×2 «il più critico» ----------

    @Test fun ringPickAnyFollowsTheMostCritical() {
        val claude = win("claude", "seven_day", 70.0)
        val codex = win("codex", "secondary", 60.0)
        assertEquals(claude, ringPickAny(listOf(codex, claude), now))
        // Codex supera Claude: il widget cambia servizio da solo.
        val codexUp = codex.copy(utilization = 80.0)
        assertEquals(codexUp, ringPickAny(listOf(codexUp, claude), now))
        assertNull(ringPickAny(emptyList(), now))
        // Le righe solo informative non contano.
        val info = UsageWindow("claude", "claude:resets", "Reset disponibili", 99.0, null, null, note = "3")
        assertNull(ringPickAny(listOf(info), now))
    }

    @Test fun ringSubAnyTexts() {
        // Senza motivo: il servizio e il reset compatto.
        val claude = win("claude", "five_hour", 40.0, now.plus(Duration.ofMinutes(200)), "Sessione 5 ore")
        assertEquals("Claude\nreset tra 3h20", ringSubAny(claude, now, utc))
        assertEquals("ChatGPT/Codex\nnessun reset", ringSubAny(win("codex", "secondary", 10.0), now, utc))
        // Con un motivo: servizio · motivo, e sotto quando arriva il reset.
        val full = win("claude", "seven_day", 100.0, Instant.parse("2026-09-11T09:00:00Z"))
        assertEquals("Claude · esaurita\nven 09:00", ringSubAny(full, now, utc))
        // Motivo senza reset: una riga sola.
        assertEquals("Claude · esaurita", ringSubAny(win("claude", "seven_day", 100.0), now, utc))
    }

    // ---------- mod. 63 e 62: widget con più servizi (logica) ----------

    @Test fun multiSpecRoundTrip() {
        val specs = listOf(
            MultiSpec(),
            MultiSpec(WidgetLook.BAR, auto = true, count = 3),
            MultiSpec(WidgetLook.LIGHT, auto = false, count = 1, services = listOf("codex", "claude")),
            MultiSpec(WidgetLook.NUMBER, auto = false, count = 4, services = listOf("claude", "codex", "gemini", "cursor")),
        )
        for (s in specs) assertEquals(s, decodeMultiSpec(encodeMultiSpec(s)))
        assertEquals("look=ring;auto=1;count=3;services=", encodeMultiSpec(MultiSpec(count = 3)))
        assertEquals("look=bar;auto=0;count=1;services=claude,codex",
            encodeMultiSpec(MultiSpec(WidgetLook.BAR, auto = false, services = listOf("claude", "codex"))))
    }

    @Test fun multiSpecInvalidValuesGoBackToDefault() {
        assertEquals(MultiSpec(), decodeMultiSpec(null))
        assertEquals(MultiSpec(), decodeMultiSpec(""))
        assertEquals(MultiSpec(), decodeMultiSpec("rotto"))
        assertEquals(MultiSpec(), decodeMultiSpec("look=cerchio;auto=1;count=2"))
        assertEquals(WidgetLook.RING, WidgetLook.of("x"))
        // Servizi sconosciuti o doppi tolti; senza servizi validi si torna ai più critici.
        assertEquals(listOf("claude"), decodeMultiSpec("auto=0;services=claude,nessuno,claude").services)
        assertTrue(decodeMultiSpec("auto=0;services=nessuno").auto)
        // Un quinto servizio viene tagliato.
        val five = decodeMultiSpec("look=bar;auto=0;services=claude,codex,gemini,cursor,copilot")
        assertEquals(listOf("claude", "codex", "gemini", "cursor"), five.services)
        assertEquals(WidgetLook.BAR, five.look)
    }

    private val claude70 = win("claude", "seven_day", 70.0)
    private val claude20 = win("claude", "five_hour", 20.0, label = "Sessione 5 ore")
    private val codex60 = win("codex", "secondary", 60.0)
    private val gemini90 = win("gemini", "daily", 90.0)
    private val cursor10 = win("cursor", "month", 10.0)
    private val allServices = listOf(claude20, claude70, codex60, gemini90, cursor10)
    private val active = setOf("claude", "codex", "gemini", "cursor")

    @Test fun multiSlotsChosenServicesKeepTheirOrder() {
        val spec = MultiSpec(auto = false, services = listOf("codex", "claude"))
        val slots = multiSlots(spec, allServices, active, now)
        assertEquals(listOf("codex", "claude"), slots.map { it.provider })
        assertEquals(codex60, slots[0].window)
        assertEquals(claude70, slots[1].window)   // la più critica di Claude
        assertEquals(listOf<String?>(null, null), slots.map { it.message })
    }

    @Test fun multiSlotsMessages() {
        val spec = MultiSpec(auto = false, services = listOf("claude", "copilot", "perplexity"))
        val slots = multiSlots(spec, allServices, active + "copilot", now)
        assertEquals(MultiSlot("copilot", null, "nessun dato"), slots[1])
        assertEquals(MultiSlot("perplexity", null, "servizio spento"), slots[2])
    }

    @Test fun multiSlotsAutoTakesTheMostCritical() {
        val slots = multiSlots(MultiSpec(auto = true, count = 3), allServices, active, now)
        assertEquals(listOf(gemini90, claude70, codex60), slots.map { it.window })
        assertEquals(listOf("gemini", "claude", "codex"), slots.map { it.provider })
        assertEquals(listOf<String?>(null, null, null), slots.map { it.message })
        assertEquals(listOf(gemini90), multiSlots(MultiSpec(count = 1), allServices, active, now).map { it.window })
        // Una finestra per servizio: Claude entra con la settimana (70%), non con la sessione (20%).
        assertEquals(listOf(gemini90, claude70, codex60, cursor10),
            multiSlots(MultiSpec(count = 4), allServices, active, now).map { it.window })
        // Solo i servizi attivi; più posti che servizi: solo quelli che ci sono.
        assertEquals(listOf(claude70, codex60),
            multiSlots(MultiSpec(count = 4), allServices, setOf("claude", "codex"), now).map { it.window })
        // Il primo cambia quando un altro servizio lo supera.
        val codexUp = codex60.copy(utilization = 95.0)
        assertEquals(listOf(codexUp, gemini90, claude70),
            multiSlots(MultiSpec(count = 3), listOf(claude20, claude70, codexUp, gemini90, cursor10), active, now).map { it.window })
        assertTrue(multiSlots(MultiSpec(count = 3), emptyList(), active, now).isEmpty())
    }

    @Test fun multiGridShapes() {
        assertEquals(4 to 1, multiGrid(4, 250, 110))
        assertEquals(2 to 2, multiGrid(4, 250, 250))
        assertEquals(3 to 1, multiGrid(3, 250, 110))
        assertEquals(3 to 1, multiGrid(3, 250, 250))
        assertEquals(1 to 2, multiGrid(2, 110, 250))
        assertEquals(2 to 1, multiGrid(2, 250, 110))
        assertEquals(1 to 1, multiGrid(1, 250, 110))
        assertEquals(4 to 1, multiGrid(4, 250, 0))   // misure mancanti: come un 4×1
    }

    @Test fun multiBitmapSizeStaysInsideTheLimits() {
        for ((w, h, d) in listOf(Triple(250, 110, 2.75f), Triple(400, 400, 3.5f), Triple(600, 100, 4f), Triple(110, 40, 1f), Triple(0, 0, 3f))) {
            val (pw, ph) = multiBitmapSize(w, h, d)
            assertTrue("$w×$h: lato $pw×$ph", pw <= 1600 && ph <= 1600)
            assertTrue("$w×$h: area $pw×$ph", pw.toLong() * ph <= 1_200_000L)
            assertTrue(pw >= 1 && ph >= 1)
        }
        // Piccolo: nessuna riduzione.
        assertEquals(110 to 40, multiBitmapSize(110, 40, 1f))
        // Un 4×1 comune resta alla densità reale (niente testo sgranato).
        assertEquals(687 to 302, multiBitmapSize(250, 110, 2.75f))
        // Grande: ridotto, con il rapporto quasi uguale.
        val (pw, ph) = multiBitmapSize(400, 400, 3.5f)
        assertEquals(1.0, pw.toDouble() / ph, 0.01)
        assertTrue(pw < 1400)
    }

    @Test fun slotCaptionTexts() {
        val reset = win("claude", "five_hour", 40.0, now.plus(Duration.ofMinutes(200)), "Sessione 5 ore")
        assertEquals("Claude" to "tra 3h20", slotCaption(MultiSlot("claude", reset, null), now, utc))
        assertEquals("ChatGPT/Codex" to "nessun reset", slotCaption(MultiSlot("codex", codex60, null), now, utc))
        assertEquals("Copilot" to "nessun dato", slotCaption(MultiSlot("copilot", null, "nessun dato"), now, utc))
    }

    // ---------- mod. 24: widget a elenco ----------

    @Test fun listRowsSkipInfoAndFollowCriticality() {
        val info = UsageWindow("claude", "claude:resets", "Reset disponibili", 99.0, null, null, note = "3")
        val rows = listRows(listOf(cursor10, info, claude20, gemini90, codex60, claude70), now)
        assertEquals(listOf(gemini90, claude70, codex60, claude20, cursor10), rows)
        assertTrue(listRows(listOf(info), now).isEmpty())
    }

    @Test fun listCompactBelowHundredDp() {
        assertTrue(listCompact(80))
        assertTrue(listCompact(40))
        assertTrue(listCompact(100))
        assertTrue(listCompact(114))   // intestazione di 48 dp: sotto i 115 dp l'elenco mostrerebbe una riga tagliata
        assertFalse(listCompact(115))
        assertFalse(listCompact(120))
        assertFalse(listCompact(0))   // misura mancante: elenco normale
    }

    @Test fun listHeaderTexts() {
        val at1405 = Instant.parse("2026-09-09T14:05:30Z").toEpochMilli()
        assertEquals("Aggiornato alle 14:05", listHeader(at1405, 0, utc))
        assertEquals("Aggiornato alle 14:05 · 2 con errori", listHeader(at1405, 2, utc))
        assertEquals("Aggiornato alle 16:05", listHeader(at1405, 0, ZoneId.of("Europe/Rome")))
        assertEquals("Mai aggiornato", listHeader(0L, 0, utc))
        assertEquals("Mai aggiornato", listHeader(0L, 3, utc))
    }

    @Test fun listRowSubTexts() {
        val soon = win("claude", "five_hour", 40.0, now.plus(Duration.ofMinutes(200)), "Sessione 5 ore")
        assertEquals("reset mer 15:20 (tra 3 h 20 min)", listRowSub(soon, now, utc))
        val full = win("claude", "seven_day", 100.0, Instant.parse("2026-09-11T09:00:00Z"))
        assertEquals("esaurita · reset ven 09:00 (tra 1 g 21 h)", listRowSub(full, now, utc))
        assertEquals("nessun reset", listRowSub(codex60, now, utc))
        assertEquals("esaurita · nessun reset", listRowSub(win("claude", "seven_day", 100.0), now, utc))
    }
}
