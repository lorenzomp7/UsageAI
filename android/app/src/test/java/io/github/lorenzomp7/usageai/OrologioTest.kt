package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/**
 * Mod. 30: dati per l'orologio Wear OS (OrologioLogic.kt). Il JSON di jsonCompleto è copiato come stringa in
 * TileLogicTest.kt del modulo wear (andata e ritorno del contratto v1).
 */
class OrologioTest {
    private val now: Instant = Instant.parse("2026-12-01T09:00:00Z")   // martedì

    // esaurita → prima di tutte
    private val codexWeek = UsageWindow(
        "codex", "codex:secondary", "Settimana", 100.0, now.plus(Duration.ofDays(3)), Duration.ofDays(7),
    )
    // 82% a 4 ore su 5 → finisce prima del reset → seconda
    private val claude5h = UsageWindow(
        "claude", "claude:five_hour", "Sessione 5 ore", 82.0, now.plus(Duration.ofHours(1)), Duration.ofHours(5),
    )
    // senza reset né previsione: 60%
    private val openrouterMonth = UsageWindow("openrouter", "openrouter:month", "Mese", 60.0, null, null)
    // account in più, 10% a 2 giorni su 7: arriva al reset
    private val claudeWork = UsageWindow(
        "claude", "claude:@2:seven_day", "Lavoro · Settimana", 10.0, now.plus(Duration.ofDays(5)), Duration.ofDays(7),
    )
    // riga informativa con importo e nota: mai all'orologio
    private val info = UsageWindow(
        "openrouter", "openrouter:prepaid", "Saldo acquistato", 99.0, null, null, note = "12,50 $", amount = 12.5,
    )
    private val all = listOf(claudeWork, info, openrouterMonth, claude5h, codexWeek)

    @Test
    fun righeNellOrdineDiCriticalFirstSenzaInformative() {
        val righe: List<RigaOrologio> = orologioRighe(all, now)
        assertEquals(3, righe.size)
        assertEquals(listOf("ChatGPT/Codex sett.", "Claude 5 h", "OpenRouter mese"), righe.map { it.nome })
        assertEquals(listOf(100, 82, 60), righe.map { it.pct })
        assertEquals(listOf(now.plus(Duration.ofDays(3)), now.plus(Duration.ofHours(1)), null), righe.map { it.reset })
        val attese: List<UsageWindow> = criticalFirst(all, now).take(3)
        assertEquals(attese.map { it.key }, listOf("codex:secondary", "claude:five_hour", "openrouter:month"))
        assertEquals(4, orologioRighe(all, now, n = 10).size)   // l'informativa resta fuori
        assertTrue(orologioRighe(all, now, n = 0).isEmpty())
    }

    @Test
    fun etichetteBrevi() {
        assertEquals("5 h", orologioEtichetta("Sessione 5 ore"))
        assertEquals("sett.", orologioEtichetta("Settimana"))
        assertEquals("mese", orologioEtichetta("Mese"))
        assertEquals("3 h", orologioEtichetta("Finestra 3 ore"))
        assertEquals("2 g", orologioEtichetta("Finestra 2 giorni"))
        assertEquals("Lavoro · sett.", orologioEtichetta("Lavoro · Settimana"))
        assertEquals("Lavoro · 5 h", orologioEtichetta("Lavoro · Sessione 5 ore"))
        assertEquals("Crediti", orologioEtichetta("Crediti"))
        assertEquals("Una finestra molt…", orologioEtichetta("Una finestra molto lunga davvero"))
        assertEquals(18, orologioEtichetta("Una finestra molto lunga davvero").length)
        assertEquals("Finestra x ore", orologioEtichetta("Finestra x ore"))
    }

    @Test
    fun nomeLungoAccorciatoA24() {
        val w = UsageWindow("kimi", "kimi:x", "Una finestra molto lunga davvero", 5.0, null, null)
        val nome: String = orologioRighe(listOf(w), now).single().nome
        assertEquals(24, nome.length)
        assertEquals("Kimi Code Una finestra …", nome)
        val account = orologioRighe(listOf(claudeWork), now).single().nome
        assertEquals("Claude Lavoro · sett.", account)
    }

    @Test
    fun percentualeArrotondataELimitata() {
        val a = UsageWindow("claude", "claude:a", "Settimana", 82.5, null, null)
        val b = UsageWindow("claude", "claude:b", "Mese", 1234.0, null, null)
        val c = UsageWindow("claude", "claude:c", "Sessione 5 ore", -3.0, null, null)
        assertEquals(listOf(999, 83, 0), orologioRighe(listOf(a, b, c), now).map { it.pct })
    }

    @Test
    fun jsonCompleto() {
        assertEquals(
            "{\"v\":1,\"t\":1796115600000,\"righe\":[" +
                "{\"n\":\"ChatGPT/Codex sett.\",\"p\":100,\"r\":1796374800}," +
                "{\"n\":\"Claude 5 h\",\"p\":82,\"r\":1796119200}," +
                "{\"n\":\"OpenRouter mese\",\"p\":60}]}",
            orologioJson(all, now),
        )
    }

    @Test
    fun jsonSenzaNoteNeImportiNeCredenziali() {
        val json: String = orologioJson(all, now)
        assertFalse(json.contains("12,50"))
        assertFalse(json.contains("12.5"))
        assertFalse(json.contains("Saldo"))
        assertFalse(json.contains("note"))
        assertFalse(json.contains("key"))
        assertFalse(json.contains("openrouter:"))
    }

    @Test
    fun listaVuota() {
        assertEquals("{\"v\":1,\"t\":1796115600000,\"righe\":[]}", orologioJson(emptyList(), now))
        assertEquals("{\"v\":1,\"t\":1796115600000,\"righe\":[]}", orologioJson(listOf(info), now))
    }

    @Test
    fun virgoletteNelNomeRestanoJsonValido() {
        val w = UsageWindow("claude", "claude:@3:five_hour", "A\"B · Sessione 5 ore", 50.0, null, null)
        assertEquals("{\"v\":1,\"t\":1796115600000,\"righe\":[{\"n\":\"Claude A\\\"B · 5 h\",\"p\":50}]}", orologioJson(listOf(w), now))
    }
}
