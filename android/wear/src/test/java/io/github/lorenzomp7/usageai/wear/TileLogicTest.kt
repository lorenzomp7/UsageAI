package io.github.lorenzomp7.usageai.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Mod. 30: logica pura del riquadro dell'orologio (TileLogic.kt). */
class TileLogicTest {
    private val rome: ZoneId = ZoneId.of("Europe/Rome")
    private val now: Instant = Instant.parse("2026-12-01T09:00:00Z")   // martedì, 10:00 a Roma

    /** Copiato da OrologioTest.jsonCompleto (modulo app): il contratto v1 fra telefono e orologio. */
    private val dalTelefono = "{\"v\":1,\"t\":1796115600000,\"righe\":[" +
        "{\"n\":\"ChatGPT/Codex sett.\",\"p\":100,\"r\":1796374800}," +
        "{\"n\":\"Claude 5 h\",\"p\":82,\"r\":1796119200}," +
        "{\"n\":\"OpenRouter mese\",\"p\":60}]}"

    @Test
    fun andataERitorno() {
        val d: DatiTile = leggiDatiTile(dalTelefono)!!
        assertEquals(now, d.aggiornato)
        assertEquals(
            listOf(
                RigaTile("ChatGPT/Codex sett.", 100, now.plus(Duration.ofDays(3))),
                RigaTile("Claude 5 h", 82, now.plus(Duration.ofHours(1))),
                RigaTile("OpenRouter mese", 60, null),
            ),
            d.righe,
        )
        assertEquals(
            listOf("100% · ven 10:00", "82% · 1 h 00", "60%"),
            d.righe.map { valoreRigaTile(it, now, rome) },
        )
    }

    @Test
    fun versioneDiversaORottoONull() {
        assertNull(leggiDatiTile(dalTelefono.replace("\"v\":1", "\"v\":2")))
        assertNull(leggiDatiTile(dalTelefono.replace("\"v\":1", "\"v\":\"1\"")))
        assertNull(leggiDatiTile("{\"v\":1,\"t\":1796115600000"))
        assertNull(leggiDatiTile("[1,2,3]"))
        assertNull(leggiDatiTile(""))
        assertNull(leggiDatiTile(null))
        assertNull(leggiDatiTile("{\"v\":1,\"righe\":[]}"))                       // manca t
        assertNull(leggiDatiTile("{\"v\":1,\"t\":1796115600000}"))                 // mancano le righe
        assertNull(leggiDatiTile("{\"v\":1,\"t\":1796115600000,\"righe\":[{\"n\":\"Claude 5 h\"}]}"))   // manca p
        assertNull(leggiDatiTile("{\"v\":1,\"t\":1796115600000,\"righe\":[{\"p\":5}]}"))                 // manca n
    }

    @Test
    fun alMassimoTreRigheEValoriStrani() {
        val riga = "{\"n\":\"Claude 5 h\",\"p\":5}"
        val json = "{\"v\":1,\"t\":1796115600000,\"righe\":[$riga,$riga,$riga,$riga,$riga]}"
        assertEquals(3, leggiDatiTile(json)!!.righe.size)
        val vuoto = leggiDatiTile("{\"v\":1,\"t\":1796115600000,\"righe\":[]}")!!
        assertEquals(0, vuoto.righe.size)
        // reset enorme o negativo → nessun reset; percentuale oltre 999 → 999
        val strano = leggiDatiTile(
            "{\"v\":1,\"t\":1796115600000,\"righe\":[{\"n\":\"A\",\"p\":5000,\"r\":99999999999999},{\"n\":\"B\",\"p\":-4,\"r\":-1}]}",
        )!!
        assertEquals(listOf(RigaTile("A", 999, null), RigaTile("B", 0, null)), strano.righe)
    }

    @Test
    fun quandoBreveComeWindows() {
        assertEquals("42 min", quandoBreve(now.plusSeconds(42 * 60 + 30), now, rome))
        assertEquals("1 h 05", quandoBreve(now.plus(Duration.ofMinutes(65)), now, rome))
        assertEquals("23 h 59", quandoBreve(now.plus(Duration.ofMinutes(23 * 60 + 59)), now, rome))
        // venerdì 4/12 alle 08:00 UTC = 09:00 a Roma
        assertEquals("ven 09:00", quandoBreve(Instant.parse("2026-12-04T08:00:00Z"), now, rome))
        // oltre 6 giorni: la data
        assertEquals("05/12", quandoBreve(Instant.parse("2026-12-05T10:00:00Z"), Instant.parse("2026-11-28T09:00:00Z"), rome))
        assertEquals("07/12", quandoBreve(now.plus(Duration.ofDays(6)), now, rome))
        assertEquals("lun 09:59", quandoBreve(now.plus(Duration.ofDays(6)).minusSeconds(60), now, rome))
        assertEquals("reset in corso", quandoBreve(now.minusSeconds(1), now, rome))
        assertEquals("reset in corso", quandoBreve(now, now, rome))
        assertNull(quandoBreve(null, now, rome))
    }

    @Test
    fun piedeCorto() {
        val d = DatiTile(now, emptyList())
        assertNull(piedeTile(d, true, now, rome))                       // spento: lo dice il messaggio
        assertNull(piedeTile(null, true, now, rome))
        assertNull(piedeTile(null, false, now, rome))                   // nessun dato: idem
        assertEquals("dati di 2 h fa", piedeTile(d, false, now.plus(Duration.ofMinutes(150)), rome))
        assertEquals("dati di 3 g fa", piedeTile(d, false, now.plus(Duration.ofDays(3)), rome))
        assertEquals("dati di 47 h fa", piedeTile(d, false, now.plus(Duration.ofHours(47)), rome))
        val d1432 = DatiTile(Instant.parse("2026-12-01T13:32:00Z"), emptyList())   // 14:32 a Roma
        assertEquals("agg. 14:32", piedeTile(d1432, false, Instant.parse("2026-12-01T14:00:00Z"), rome))
        assertEquals("agg. 14:32", piedeTile(d1432, false, Instant.parse("2026-12-01T14:32:00Z"), rome))   // un'ora esatta
        // una riga sola anche in fondo al cerchio di un orologio piccolo
        assertTrue(piedeTile(d, false, now.plus(Duration.ofDays(999)), rome)!!.length <= 16)
    }

    @Test
    fun messaggioAlPostoDelleRighe() {
        val vuoto = DatiTile(now, emptyList())
        val pieno: DatiTile = leggiDatiTile(dalTelefono)!!
        assertEquals("Invio spento sul telefono", messaggioTile(pieno, true))
        assertEquals("Invio spento sul telefono", messaggioTile(null, true))
        assertEquals("Accendi l'invio in UsageAI sul telefono", messaggioTile(null, false))
        assertEquals("Nessuna finestra da mostrare", messaggioTile(vuoto, false))
        assertNull(messaggioTile(pieno, false))
        // al massimo due righe dove il cerchio è largo
        for (m in listOf(messaggioTile(null, true), messaggioTile(null, false), messaggioTile(vuoto, false))) {
            assertTrue(m!!.length <= 40)
        }
    }

    @Test
    fun valoreSenzaReset() {
        assertEquals("60%", valoreRigaTile(RigaTile("OpenRouter mese", 60, null), now, rome))
        assertEquals("82% · reset in corso", valoreRigaTile(RigaTile("Claude 5 h", 82, now), now, rome))
    }

    @Test
    fun letturaDallaDataLayerSoloSenzaDati() {
        assertTrue(cercaNellaDataLayer(null, false))
        assertTrue(cercaNellaDataLayer("rotto", false))
        assertFalse(cercaNellaDataLayer(null, true))                    // il telefono ha spento l'invio
        assertFalse(cercaNellaDataLayer(dalTelefono, false))            // dati già salvati
    }

    @Test
    fun ilPiuRecenteFraITelefoni() {
        val vecchio = dalTelefono.replace("1796115600000", "1796112000000")
        assertEquals(dalTelefono, jsonPiuRecente(listOf(vecchio, null, "rotto", dalTelefono)))
        assertEquals(dalTelefono, jsonPiuRecente(listOf(dalTelefono, vecchio)))
        assertEquals(vecchio, jsonPiuRecente(listOf(vecchio)))
        assertNull(jsonPiuRecente(listOf(null, "rotto")))
        assertNull(jsonPiuRecente(emptyList()))
    }

    @Test
    fun coloriAlleSoglie() {
        val bianco = 0xFFFFFFFF.toInt()
        val arancione = 0xFFFFB74D.toInt()
        val rosso = 0xFFE57373.toInt()
        assertEquals(bianco, coloreTile(0))
        assertEquals(bianco, coloreTile(74))
        assertEquals(arancione, coloreTile(75))
        assertEquals(arancione, coloreTile(89))
        assertEquals(rosso, coloreTile(90))
        assertEquals(rosso, coloreTile(999))
    }
}
