package io.github.lorenzomp7.usageai.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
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

    @Test fun titoloAlMassimoSeiCaratteriConAbbreviazioniFisse() {
        // Revisione B3, punto 6: il testo breve deve stare sotto i 7 caratteri; il nome intero resta nella descrizione.
        assertEquals("GPT", titoloComplicazione("ChatGPT/Codex 5 h"))
        assertEquals("Claude", titoloComplicazione("Claude Lavoro · 5 h"))
        assertEquals("Pplx", titoloComplicazione("Perplexity mese"))
        assertEquals("Kimi", titoloComplicazione("Kimi Code 5 h"))
        assertEquals("Moon", titoloComplicazione("Moonshot (API) saldo"))
        assertEquals("Amp", titoloComplicazione("Amp"))
        assertEquals("Copilt", titoloComplicazione("  Copilot mese"))
        // Un servizio sconosciuto: la prima parola, al massimo 6 caratteri.
        assertEquals("Sconos", titoloComplicazione("Sconosciuto 5 h"))
        assertEquals("GPT", datiComplicazione(dati(RigaTile("ChatGPT/Codex 5 h", 82, null)), spento = false)!!.titolo)
        assertEquals("ChatGPT/Codex 5 h, 82%", datiComplicazione(dati(RigaTile("ChatGPT/Codex 5 h", 82, null)), spento = false)!!.descrizione)
    }

    /** I nomi dei servizi del telefono (PROVIDER_NAMES in UsageLogic.kt del modulo app). */
    private fun nomiDeiServizi(): List<String> {
        val rel = "src/main/java/io/github/lorenzomp7/usageai/UsageLogic.kt"
        val f = listOf(File("../app/$rel"), File("app/$rel"), File("android/app/$rel")).first { it.exists() }
        val blocco = f.readText().substringAfter("val PROVIDER_NAMES = linkedMapOf(").substringBefore("\n)")
        return Regex("\"[a-z]+\" to \"([^\"]+)\"").findAll(blocco).map { it.groupValues[1] }.toList()
    }

    @Test fun ogniServizioNotoHaUnTitoloBreveFisso() {
        val nomi = nomiDeiServizi()
        assertTrue(nomi.toString(), nomi.size >= 19 && "ChatGPT/Codex" in nomi)
        for (n in nomi) {
            val atteso: String? = Complicazione.TITOLI[n]
            assertTrue("$n senza abbreviazione fissa in Complicazione.TITOLI", atteso != null)
            assertTrue("$n → $atteso", atteso!!.length in 1..6)
            // Il telefono manda «<servizio> <finestra>»: il titolo è quello fisso, anche per un account in più.
            assertEquals(n, atteso, titoloComplicazione("$n 5 h"))
            assertEquals(n, atteso, titoloComplicazione("$n Lavoro · sett."))
            assertEquals(n, atteso, titoloComplicazione(n))
        }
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
