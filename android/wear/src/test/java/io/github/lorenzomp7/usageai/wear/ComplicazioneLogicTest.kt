package io.github.lorenzomp7.usageai.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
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

    @Test fun validaTreOreDopoLInvioOFinoAlReset() {
        // Revisione B3, punto 2: senza dati nuovi il quadrante non mostra per giorni un valore vecchio.
        assertEquals(Duration.ofHours(3), Complicazione.VALIDITA)
        val senzaReset = datiComplicazione(dati(RigaTile("Claude 5 h", 82, null)), spento = false)!!
        assertEquals(t.plus(Duration.ofHours(3)), senzaReset.validaFino)
        // Reset prima delle 3 ore: dopo il reset la percentuale non vale più.
        val reset = t.plus(Duration.ofMinutes(40))
        assertEquals(reset, datiComplicazione(dati(RigaTile("Claude 5 h", 82, reset)), spento = false)!!.validaFino)
        // Reset più lontano, o già passato quando il telefono ha mandato i dati: valgono le 3 ore.
        assertEquals(t.plus(Duration.ofHours(3)),
            datiComplicazione(dati(RigaTile("Claude sett.", 82, t.plus(Duration.ofDays(2)))), spento = false)!!.validaFino)
        assertEquals(t.plus(Duration.ofHours(3)),
            datiComplicazione(dati(RigaTile("Claude 5 h", 82, t.minusSeconds(60))), spento = false)!!.validaFino)
    }
}
