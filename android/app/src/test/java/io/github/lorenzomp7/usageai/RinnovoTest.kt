package io.github.lorenzomp7.usageai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rev. 6 (A2): il rinnovo del token di Codex e Grok e il suo salvataggio non si annullano a metà. */
class RinnovoTest {
    @Test(timeout = 10_000) fun annullareDuranteIlRinnovoNonPerdeIlTokenRuotato() = runBlocking {   // mod. 67 (N11)
        val gate = CompletableDeferred<Unit>()
        var salvato: String? = null
        // Il controllo si annulla mentre la risposta di /oauth/token è in viaggio (tocco sul widget, schermata chiusa).
        val job = launch { rinnovaSenzaAnnullare<String>({ gate.await(); "nuovo" }, nonSalvato = { _, e -> throw e }) { salvato = it } }
        yield()
        job.cancel()
        gate.complete(Unit)
        withTimeout(5_000) { job.join() }
        assertEquals("nuovo", salvato)
    }

    @Test fun senzaAnnullamentoRestituisceESalvaUnaVolta() = runBlocking {
        val salvati = mutableListOf<String>()
        val t = rinnovaSenzaAnnullare({ "token" }, nonSalvato = { _, e -> throw e }) { salvati += it }
        assertEquals("token", t)
        assertEquals(listOf("token"), salvati)
    }

    @Test fun rinnovoFallitoNonSalvaNiente() = runBlocking {
        var salvato: String? = null
        val e = runCatching { rinnovaSenzaAnnullare<String>({ throw AuthException("Accesso scaduto") }, nonSalvato = { _, e -> throw e }) { salvato = it } }.exceptionOrNull()
        assertTrue(e is AuthException)
        assertNull(salvato)
    }
}
