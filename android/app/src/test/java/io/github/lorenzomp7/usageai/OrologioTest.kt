package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    // ---------- invio e cancellazione senza corse con l'interruttore ----------

    /** Le preferenze del telefono: setAcceso fa come OrologioPrefs.setOn (epoca nuova solo se cambia). */
    private class Stato(var on: Boolean = false) : StatoOrologio {
        var ep: Long = 0
        var sent: Boolean = false
        fun setAcceso(v: Boolean) {
            ep = orologioNuovaEpoca(ep, on, v)
            on = v
        }
        override fun acceso(): Boolean = on
        override fun epoca(): Long = ep
        override fun mandato(): Boolean = sent
        override fun setMandato(mandato: Boolean) { sent = mandato }
    }

    /**
     * La Data Layer finta: le operazioni restano in sospeso finché il test non le completa, nell'ordine che vuole
     * (anche una cancellazione applicata prima di una scrittura partita prima). «dato» è quello che vede l'orologio.
     */
    private class Canale : CanaleOrologio {
        var dato: String? = null
        val sospese = ArrayList<Pair<String?, (Boolean) -> Unit>>()   // json da scrivere (null = cancella), fatto
        var chiamate = 0
        override fun scrivi(json: String, t: Long, fatto: (Boolean) -> Unit) { chiamate++; sospese.add(json to fatto) }
        override fun cancella(fatto: (Boolean) -> Unit) { chiamate++; sospese.add(null to fatto) }
        fun completa(i: Int = 0, ok: Boolean = true) {
            val (json, fatto) = sospese.removeAt(i)
            if (ok) dato = json
            fatto(ok)
        }
        fun completaTutte() { while (sospese.isNotEmpty()) completa() }
    }

    @Test
    fun azioneEEpoca() {
        assertEquals(AzioneOrologio.INVIA, azioneOrologio(acceso = true, mandato = false))
        assertEquals(AzioneOrologio.INVIA, azioneOrologio(acceso = true, mandato = true))
        assertEquals(AzioneOrologio.CANCELLA, azioneOrologio(acceso = false, mandato = true))
        assertEquals(AzioneOrologio.NIENTE, azioneOrologio(acceso = false, mandato = false))
        assertEquals(4L, orologioNuovaEpoca(4L, primaAcceso = true, oraAcceso = true))
        assertEquals(4L, orologioNuovaEpoca(4L, primaAcceso = false, oraAcceso = false))
        assertEquals(5L, orologioNuovaEpoca(4L, primaAcceso = false, oraAcceso = true))
        assertEquals(5L, orologioNuovaEpoca(4L, primaAcceso = true, oraAcceso = false))
        assertTrue(orologioPuoScrivere(true, 3L, 3L))
        assertFalse(orologioPuoScrivere(false, 3L, 3L))
        assertFalse(orologioPuoScrivere(true, 3L, 5L))
        assertTrue(orologioAzzeraMandato(false, 3L, 3L))
        assertFalse(orologioAzzeraMandato(true, 3L, 4L))
        assertFalse(orologioAzzeraMandato(false, 3L, 5L))
        assertTrue(orologioCancellaDopoScrittura(false))
        assertFalse(orologioCancellaDopoScrittura(true))
    }

    @Test
    fun maiAccesoNessunaChiamata() {
        val stato = Stato()
        val canale = Canale()
        InvioOrologio(stato, canale).dopo(all, now)   // un controllo
        stato.setAcceso(false)                         // «Salva» con l'interruttore spento
        InvioOrologio(stato, canale).dopo(all, now)
        assertEquals(0, canale.chiamate)
        assertFalse(stato.sent)
    }

    @Test
    fun accesoScriveESpentoCancella() {
        val stato = Stato()
        val canale = Canale()
        val invio = InvioOrologio(stato, canale)
        stato.setAcceso(true)
        invio.dopo(all, now)
        assertTrue(stato.sent)                         // vero già prima che la scrittura finisca
        canale.completaTutte()
        assertEquals(orologioJson(all, now), canale.dato)
        stato.setAcceso(false)
        invio.dopo(all, now)
        canale.completaTutte()
        assertNull(canale.dato)
        assertFalse(stato.sent)
        invio.dopo(all, now)                           // controlli successivi: nessuna chiamata
        assertEquals(2, canale.chiamate)
    }

    @Test
    fun spentoTraDecisioneEScritturaNonScrive() {
        val stato = Stato(on = true)
        val canale = Canale()
        val invio = InvioOrologio(stato, canale)
        val epocaDecisione: Long = stato.epoca()       // il controllo ha letto «acceso»…
        stato.setAcceso(false)                         // …poi «Salva» con l'interruttore spento
        InvioOrologio(stato, canale).dopo(all, now)    // mai mandato: nessuna cancellazione
        invio.invia(all, now, epocaDecisione)          // il controllo arriva a putDataItem
        assertEquals(0, canale.chiamate)
        assertNull(canale.dato)
        assertFalse(stato.sent)
    }

    @Test
    fun spentoESubitoRiaccesoNonScriveIlVecchio() {
        val stato = Stato(on = true)
        val canale = Canale()
        val epocaDecisione: Long = stato.epoca()
        stato.setAcceso(false)
        stato.setAcceso(true)                          // «Salva» acceso: manda lui i dati nuovi
        InvioOrologio(stato, canale).invia(all, now, epocaDecisione)
        assertEquals(0, canale.chiamate)
    }

    @Test
    fun scritturaFinitaDopoLoSpegnimentoVieneCancellata() {
        val stato = Stato()
        val canale = Canale()
        val invio = InvioOrologio(stato, canale)
        stato.setAcceso(true)
        invio.dopo(all, now)                           // scrittura in volo
        stato.setAcceso(false)
        invio.dopo(all, now)                           // «Salva» spento: mandato è già vero → cancella
        assertEquals(2, canale.sospese.size)
        canale.completa(1)                             // caso peggiore: la cancellazione arriva prima…
        assertNull(canale.dato)
        assertFalse(stato.sent)
        canale.completa(0)                             // …poi la scrittura: il dato arriva all'orologio
        assertEquals(orologioJson(all, now), canale.dato)
        assertTrue(stato.sent)                         // e parte subito un'altra cancellazione
        assertEquals(1, canale.sospese.size)
        canale.completaTutte()
        assertNull(canale.dato)
        assertFalse(stato.sent)
    }

    @Test
    fun cancellazioneDopoScritturaTardivaFallitaSiRiprova() {
        val stato = Stato()
        val canale = Canale()
        val invio = InvioOrologio(stato, canale)
        stato.setAcceso(true)
        invio.dopo(all, now)
        stato.setAcceso(false)
        invio.dopo(all, now)
        canale.completa(1)                             // cancellazione prima della scrittura
        canale.completa(0)                             // scrittura tardiva: dato sull'orologio
        canale.completa(ok = false)                    // e la cancellazione che segue fallisce
        assertEquals(orologioJson(all, now), canale.dato)
        assertTrue(stato.sent)
        invio.dopo(all, now.plusSeconds(900))          // il controllo dopo riprova
        canale.completaTutte()
        assertNull(canale.dato)
        assertFalse(stato.sent)
    }

    @Test
    fun scritturaFallitaDopoLoSpegnimentoCancellaLoStesso() {
        val stato = Stato()
        val canale = Canale()
        val invio = InvioOrologio(stato, canale)
        stato.setAcceso(true)
        invio.dopo(all, now)
        canale.completaTutte()                         // un dato vecchio è sull'orologio
        invio.dopo(all, now.plusSeconds(900))          // il controllo dopo: scrittura in volo
        stato.setAcceso(false)
        canale.completa(0, ok = false)                 // fallisce dopo lo spegnimento
        canale.completaTutte()                         // la cancellazione partita lo stesso
        assertNull(canale.dato)
        assertFalse(stato.sent)
    }

    @Test
    fun cancellazioneFinitaDopoLaRiaccensioneNonAzzeraMandato() {
        val stato = Stato()
        val canale = Canale()
        val invio = InvioOrologio(stato, canale)
        stato.setAcceso(true)
        invio.dopo(all, now)
        canale.completaTutte()
        stato.setAcceso(false)
        invio.dopo(all, now)                           // cancellazione in volo
        stato.setAcceso(true)
        invio.dopo(all, now)                           // riacceso: scrittura in volo
        canale.completa(1)                             // caso peggiore: la scrittura prima…
        canale.completa(0)                             // …la cancellazione dopo: l'orologio resta vuoto
        assertNull(canale.dato)
        assertTrue(stato.sent)                         // ma «mandato» resta vero
        invio.dopo(all, now.plusSeconds(900))          // e il controllo dopo rimanda i dati
        canale.completaTutte()
        assertEquals(orologioJson(all, now.plusSeconds(900)), canale.dato)
    }

    @Test
    fun cancellazioneFallitaSiRiprovaAlControlloDopo() {
        val stato = Stato()
        val canale = Canale()
        val invio = InvioOrologio(stato, canale)
        stato.setAcceso(true)
        invio.dopo(all, now)
        canale.completaTutte()
        stato.setAcceso(false)
        invio.dopo(all, now)
        canale.completa(ok = false)                    // per esempio Play Services non risponde
        assertTrue(stato.sent)
        assertEquals(orologioJson(all, now), canale.dato)
        invio.dopo(all, now.plusSeconds(900))          // il controllo dopo, sempre spento: riprova
        canale.completaTutte()
        assertNull(canale.dato)
        assertFalse(stato.sent)
    }
}
