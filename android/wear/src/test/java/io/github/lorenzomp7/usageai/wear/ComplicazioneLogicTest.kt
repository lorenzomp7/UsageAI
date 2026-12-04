package io.github.lorenzomp7.usageai.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun titoloAlMassimoSetteCaratteriConAbbreviazioniFisse() {
        // Il titolo al massimo 7 caratteri (documentazione ufficiale; «meno di 7» vale solo per il testo); il nome
        // intero resta nella descrizione.
        assertEquals("GPT", titoloComplicazione("ChatGPT/Codex 5 h"))
        assertEquals("Claude", titoloComplicazione("Claude Lavoro · 5 h"))
        assertEquals("Pplx", titoloComplicazione("Perplexity mese"))
        assertEquals("Kimi", titoloComplicazione("Kimi Code 5 h"))
        assertEquals("Moon", titoloComplicazione("Moonshot (API) saldo"))
        assertEquals("Amp", titoloComplicazione("Amp"))
        assertEquals("Copilot", titoloComplicazione("  Copilot mese"))
        assertEquals("Mistral", titoloComplicazione("Mistral mese"))
        assertEquals("OpenR.", titoloComplicazione("OpenRouter saldo"))
        assertEquals("OpenC.", titoloComplicazione("OpenCode 5 h"))
        assertEquals("Windsrf", titoloComplicazione("Windsurf mese"))
        // Un servizio sconosciuto: la prima parola, al massimo 7 caratteri.
        assertEquals("Sconosc", titoloComplicazione("Sconosciuto 5 h"))
        assertEquals("GPT", datiComplicazione(dati(RigaTile("ChatGPT/Codex 5 h", 82, null)), spento = false)!!.titolo)
        assertEquals("ChatGPT/Codex 5 h, 82%", datiComplicazione(dati(RigaTile("ChatGPT/Codex 5 h", 82, null)), spento = false)!!.descrizione)
    }

    /** I nomi dei servizi del telefono (PROVIDER_NAMES in UsageLogic.kt del modulo app). */
    private fun nomiDeiServizi(): List<String> {
        val rel = "src/main/java/io/github/lorenzomp7/usageai/UsageLogic.kt"
        val f = listOf(File("../app/$rel"), File("app/$rel"), File("android/app/$rel")).first { it.exists() }
        val blocco = f.readText().substringAfter("val PROVIDER_NAMES = linkedMapOf(").substringBefore("\n)")
        // Qualunque chiave (anche con cifre); e tante voci quante righe con « to » nell'elenco.
        val nomi = Regex("\"[^\"]+\" to \"([^\"]+)\"").findAll(blocco).map { it.groupValues[1] }.toList()
        assertEquals(blocco.lines().count { " to \"" in it }, nomi.size)
        return nomi
    }

    @Test fun ogniServizioNotoHaUnTitoloBreveFisso() {
        val nomi = nomiDeiServizi()
        assertTrue(nomi.toString(), nomi.size >= 19 && "ChatGPT/Codex" in nomi)
        for (n in nomi) {
            val atteso: String? = Complicazione.TITOLI[n]
            assertTrue("$n senza abbreviazione fissa in Complicazione.TITOLI", atteso != null)
            assertTrue("$n → $atteso", atteso!!.length in 1..7)
            // Il telefono manda «<servizio> <finestra>»: il titolo è quello fisso, anche per un account in più.
            assertEquals(n, atteso, titoloComplicazione("$n 5 h"))
            assertEquals(n, atteso, titoloComplicazione("$n Lavoro · sett."))
            assertEquals(n, atteso, titoloComplicazione(n))
        }
    }

    @Test fun ilTestoStaSottoISetteCaratteri() {
        // Il testo breve («82%») deve stare sotto i 7 caratteri: la percentuale arriva al massimo a 999.
        for (p in listOf(0, 7, 82, 100, 120, 999, -3)) {
            val t = datiComplicazione(dati(RigaTile("Claude 5 h", p, null)), spento = false)!!.testo
            assertTrue(t, t.length < 7)
        }
    }

    @Test fun datoScadutoNonSiMostra() {
        // Revisione delle correzioni, punto 3: dopo validaFino il servizio manda «nessun dato» da sé.
        val c = datiComplicazione(dati(RigaTile("Claude 5 h", 82, null)), spento = false)!!
        assertTrue(c.valida(t))
        assertTrue(c.valida(c.validaFino.minusSeconds(1)))
        assertFalse(c.valida(c.validaFino))
        assertFalse(c.valida(c.validaFino.plusSeconds(3600)))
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
