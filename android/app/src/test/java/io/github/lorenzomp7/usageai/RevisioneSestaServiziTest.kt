package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Sesta revisione, servizi (B1): ogni correzione ha qui il test che fallisce senza di essa. Gli stessi casi sono in
 * windows/tests/test_revisione6_servizi.py.
 */
class RevisioneSestaServiziTest {

    /** Sorgente dell'app (regola 0.6: Gradle e run_kt.sh partono da android/app). */
    private fun sorgente(nome: String): String = listOf(
        "src/main/java/io/github/lorenzomp7/usageai/$nome",
        "app/src/main/java/io/github/lorenzomp7/usageai/$nome",
        "android/app/src/main/java/io/github/lorenzomp7/usageai/$nome",
    ).map { File(it) }.first { it.exists() }.readText()

    // --- S3: Windsurf «Accedi» non risalva una sessione scaduta ---------------------------------------------------

    private fun windsurfJson(session: String) = """{"devin_session_token":"$session","devin_auth1_token":"a1",""" +
        """"devin_account_id":"acc","devin_primary_org_id":"org"}"""

    @Test
    fun windsurfBundleIsNew_soloSeLaSessioneCambia() {
        val found = windsurfAuth(windsurfJson("NUOVA"))!!
        assertFalse(windsurfBundleIsNew(windsurfJson("NUOVA"), found))   // la sessione già salvata (scaduta)
        assertTrue(windsurfBundleIsNew(windsurfJson("VECCHIA"), found))  // rifatto l'accesso: token cambiato
        assertTrue(windsurfBundleIsNew(null, found))                      // niente di salvato
        assertTrue(windsurfBundleIsNew("non è json", found))
        assertTrue(windsurfBundleIsNew("{\"devin_session_token\":\"x\\ny\",\"devin_auth1_token\":\"a\"," +
            "\"devin_account_id\":\"b\",\"devin_primary_org_id\":\"c\"}", found))   // salvata illeggibile
    }

    @Test
    fun loginActivity_confrontaConLaCredenzialeSalvata() {
        val src = sorgente("LoginActivity.kt")
        assertTrue(src.contains("windsurfBundleIsNew(Store(this).credential(service.id), auth)"))
        assertTrue(src.contains("if (auth == null || !nuovo)"))
    }
}
