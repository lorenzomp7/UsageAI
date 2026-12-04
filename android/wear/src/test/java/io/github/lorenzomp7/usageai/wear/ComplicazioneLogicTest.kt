package io.github.lorenzomp7.usageai.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/** Mod. 30, sesta tornata (D32): la complicazione «UsageAI» mostra la riga più critica mandata dal telefono. */
class ComplicazioneLogicTest {
    private val t: Instant = Instant.parse("2026-12-04T12:00:00Z")

    private fun dati(vararg righe: RigaTile) = DatiTile(t, righe.toList())

    @Test fun primaRigaConPercentualeNomeBreveEDescrizione() {
        val c = datiComplicazione(dati(RigaTile("Claude 5 h", 82, null), RigaTile("Gemini sett.", 40, null)), spento = false)!!
        assertEquals(82, c.pct)
        assertEquals("82%", c.testo)
        assertEquals("Claude", c.titolo)
        assertEquals("Claude 5 h, 82%", c.descrizione)
        assertEquals(82f, c.valoreAnello, 0f)
    }

    @Test fun spentoOSenzaDatiNiente() {
        assertNull(datiComplicazione(dati(RigaTile("Claude 5 h", 82, null)), spento = true))
        assertNull(datiComplicazione(null, spento = false))
        assertNull(datiComplicazione(dati(), spento = false))
    }

    @Test fun titoloAlMassimoSetteCaratteri() {
        assertEquals("ChatGPT", titoloComplicazione("ChatGPT/Codex 5 h"))
        assertEquals("Claude", titoloComplicazione("Claude Lavoro · 5 h"))
        assertEquals("Perplex", titoloComplicazione("Perplexity mese"))
        assertEquals("Amp", titoloComplicazione("Amp"))
        assertEquals("Copilot", titoloComplicazione("  Copilot mese"))
    }

    @Test fun oltreCentoIlTestoRestaMaLAnelloSiFermaACento() {
        // Il testo dice quanto si è consumato davvero; l'anello (RANGED_VALUE da 0 a 100) non può andare oltre.
        val c = datiComplicazione(dati(RigaTile("Claude 5 h", 120, null)), spento = false)!!
        assertEquals("120%", c.testo)
        assertEquals(100f, c.valoreAnello, 0f)
        assertEquals("Claude 5 h, 120%", c.descrizione)
        assertEquals(0f, datiComplicazione(dati(RigaTile("Claude 5 h", -3, null)), spento = false)!!.valoreAnello, 0f)
    }
}
