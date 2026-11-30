package io.github.lorenzomp7.usageai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mod. 35: aggiornamento dall'app, parte pura (lettura di update-android.json e verifiche). */
class UpdaterTest {
    private val sha = "a".repeat(64)
    private val apk = "https://github.com/lorenzomp7/UsageAI/releases/download/ultima-build/UsageAI.apk"

    private fun json(
        versionCode: String = "1234",
        sha256: String = sha,
        url: String = apk,
        notes: String = "Novità",
    ) = """{"versionCode": $versionCode, "versionName": "2.5", "sha256": "$sha256", "apk": "$url",
            "commit": "abc1234", "notes": "$notes", "published": "2026-11-30T10:00:00Z"}"""

    @Test fun parsesValidJson() {
        val info = parseUpdateInfo(json())
        assertEquals(UpdateInfo(1234L, "2.5", sha, apk, "Novità"), info)
        assertEquals(sha, parseUpdateInfo(json(sha256 = "A".repeat(64)))?.sha256)
        assertNotNull(parseUpdateInfo(json(url = apk.replace("UsageAI/", "usageai/"))))
        assertEquals(300, parseUpdateInfo(json(notes = "x".repeat(500)))?.notes?.length)
    }

    @Test fun rejectsWrongSha256() {
        assertNull(parseUpdateInfo(json(sha256 = "abc")))
        assertNull(parseUpdateInfo(json(sha256 = "g".repeat(64))))
    }

    @Test fun rejectsApkOutsideTheRepo() {
        assertNull(parseUpdateInfo(json(url = "https://evil.example/UsageAI.apk")))
        assertNull(parseUpdateInfo(json(url = "https://github.com/altro/UsageAI/releases/download/x/UsageAI.apk")))
        assertNull(parseUpdateInfo(json(url = apk.replace("ultima-build", "../../x"))))
    }

    @Test fun rejectsMissingOrBadVersionCode() {
        assertNull(parseUpdateInfo("""{"versionName": "2.5", "sha256": "$sha", "apk": "$apk"}"""))
        assertNull(parseUpdateInfo(json(versionCode = "0")))
        assertNull(parseUpdateInfo(json(versionCode = "\"1234\"")))
        assertNull(parseUpdateInfo(json(versionCode = "null")))
        assertNull(parseUpdateInfo("non è json"))
        assertNull(parseUpdateInfo("[1, 2]"))
    }

    @Test fun newerAndNotifyOncePerVersion() {
        val info = parseUpdateInfo(json(versionCode = "1057"))!!
        assertTrue(isNewer(info, 7L))
        assertTrue(isNewer(info, 1056L))
        assertFalse(isNewer(info, 1057L))
        assertFalse(isNewer(info, 1058L))
        assertTrue(shouldNotify(info, 0L))
        assertTrue(shouldNotify(info, 1050L))
        assertFalse(shouldNotify(info, 1057L))
    }

    @Test fun sha256OfKnownValue() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex("abc".toByteArray()))
    }

    @Test fun alteredApkIsRejected() {
        val original = "contenuto dell'APK".toByteArray()
        val expected = sha256Hex(original)
        assertTrue(digestMatches(expected, sha256Hex(original)))
        assertTrue(digestMatches(expected.uppercase(), sha256Hex(original)))
        val altered = original.copyOf().also { it[3] = (it[3] + 1).toByte() }
        assertFalse(digestMatches(expected, sha256Hex(altered)))
        assertFalse(digestMatches("", ""))
    }

    @Test fun signatureMustBeUsageAI() {
        val other = "b".repeat(64)
        assertTrue(signerAccepted(setOf(SIGNING_CERT_SHA256), setOf(SIGNING_CERT_SHA256)))
        assertTrue(signerAccepted(setOf(SIGNING_CERT_SHA256.uppercase()), setOf(SIGNING_CERT_SHA256)))
        assertFalse(signerAccepted(setOf(other), setOf(other)))
        assertFalse(signerAccepted(setOf(other), setOf(SIGNING_CERT_SHA256)))
        assertFalse(signerAccepted(setOf(SIGNING_CERT_SHA256), setOf(other)))
        assertFalse(signerAccepted(emptySet(), setOf(SIGNING_CERT_SHA256)))
    }

    // Controlla solo la trascrizione dell'impronta (formato keytool → minuscolo senza «:»). Che l'APK
    // pubblicato sia davvero firmato con questa chiave lo verifica apksigner nel workflow build-android.
    @Test fun pinnedFingerprintTranscription() {
        assertEquals(
            "8D:C8:8C:68:EF:88:DF:4A:A4:99:79:8E:F7:11:C6:F8:DB:F8:CD:71:45:34:2B:DA:69:EF:A5:02:DE:5A:6F:14"
                .replace(":", "").lowercase(),
            SIGNING_CERT_SHA256,
        )
    }

    @Test fun debugKeyIsNoLongerAccepted() {
        assertFalse(signerAccepted(setOf(DEBUG_CERT_SHA256), setOf(DEBUG_CERT_SHA256)))
        assertFalse(signerAccepted(setOf(SIGNING_CERT_SHA256), setOf(DEBUG_CERT_SHA256)))
    }

    @Test fun oldDebugInstallNeedsReinstall() {
        assertTrue(needsReinstall(setOf(DEBUG_CERT_SHA256)))
        assertTrue(needsReinstall(setOf("b".repeat(64))))
        assertFalse(needsReinstall(setOf(SIGNING_CERT_SHA256)))
        assertFalse(needsReinstall(setOf(SIGNING_CERT_SHA256.uppercase())))
        assertFalse(needsReinstall(setOf(DEBUG_CERT_SHA256, SIGNING_CERT_SHA256)))   // chiave ruotata
        assertFalse(needsReinstall(emptySet()))                                        // impronte sconosciute
    }
}
