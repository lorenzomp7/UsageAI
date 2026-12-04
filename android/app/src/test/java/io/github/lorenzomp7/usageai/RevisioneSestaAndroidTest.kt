package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Revisione sesta, Android core (B2). Dove l'aggancio non si può eseguire sulla JVM (WorkManager, Activity, manifest e
 * risorse) il test legge il sorgente: i percorsi si provano in ordine perché Gradle parte da `android/app` e
 * gli script locali anche da altre cartelle.
 */
class RevisioneSestaAndroidTest {
    private fun sorgente(relativo: String): String {
        val candidati = listOf("src/main/$relativo", "app/src/main/$relativo", "android/app/src/main/$relativo")
        val f = candidati.map { File(it) }.firstOrNull { it.isFile }
            ?: throw AssertionError("file non trovato: $relativo (provati: $candidati)")
        return f.readText(Charsets.UTF_8)
    }

    private fun kotlin(nome: String): String = sorgente("java/io/github/lorenzomp7/usageai/$nome")

    // ---------- A1: backup, passaggio a un telefono nuovo e credenziale non leggibile ----------

    @Test fun credentialPlanSeparaLeggibiliNonLeggibiliEAssenti() {
        val salvate = mapOf("claude" to "cifrata-ok", "codex" to "cifrata-rotta", "claude:@2" to "cifrata-ok")
        val leggibili = mapOf("claude" to "sk-1", "claude:@2" to "sk-2")
        val p = credentialPlan(listOf("claude", "codex", "cursor", "claude:@2"), { it in salvate }, { leggibili[it] })
        assertEquals(listOf("claude" to "sk-1", "claude:@2" to "sk-2"), p.readable)
        assertEquals(listOf("codex"), p.unreadable)   // salvata ma non decifrabile: non si salta in silenzio
        // «cursor» non ha niente di salvato: né leggibile né da segnalare
        assertFalse("cursor" in p.unreadable || p.readable.any { it.first == "cursor" })
    }

    @Test fun credentialPlanNonDecifraLeAssenti() {
        val lette = mutableListOf<String>()
        credentialPlan(listOf("a", "b"), { it == "b" }) { lette += it; "x" }
        assertEquals(listOf("b"), lette)
    }

    @Test fun testoDellaCredenzialeNonLeggibile() {
        assertTrue(UNREADABLE_CREDENTIAL_TEXT.contains("non si può più leggere"))
        assertTrue(UNREADABLE_CREDENTIAL_TEXT.contains("rifai l'accesso"))
    }

    @Test fun backupEPassaggioEscludonoTuttiIDatiDellApp() {
        val xml = sorgente("res/xml/data_extraction_rules.xml")
        for (sezione in listOf("cloud-backup", "device-transfer")) {
            val corpo = Regex("<$sezione>(.*?)</$sezione>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)
                ?: throw AssertionError("sezione <$sezione> mancante")
            for ((dominio, percorso) in listOf("sharedpref" to ".", "sharedpref" to "usageai.xml", "file" to ".",
                    "database" to ".", "file" to "storico.txt", "file" to "storico.txt.tmp", "file" to "diag.log",
                    "file" to "diag.log.tmp")) {
                assertTrue("<$sezione> non esclude $dominio $percorso",
                    Regex("""<exclude\s+domain="$dominio"\s+path="${Regex.escape(percorso)}"\s*/>""").containsMatchIn(corpo))
            }
            assertFalse("<$sezione> non deve includere niente", corpo.contains("<include"))
        }
    }

    @Test fun controlloSegnalaLeCredenzialiNonLeggibili() {
        val w = kotlin("UsageWorker.kt")
        assertTrue(w.contains("credentialPlan(all.map { it.id }, store::hasCredential, store::credential)"))
        assertFalse(w.contains(".mapNotNull { s -> store.credential("))
        assertTrue(w.contains("errors[id] = UNREADABLE_CREDENTIAL_TEXT"))
        assertTrue(w.contains("+ plan.unreadable"))
    }
}
