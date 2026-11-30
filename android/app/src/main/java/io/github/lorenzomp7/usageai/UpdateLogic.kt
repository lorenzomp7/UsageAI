package io.github.lorenzomp7.usageai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest

/**
 * Logica pura dell'aggiornamento dall'app (mod. 35), senza Android: la provano i test JUnit.
 * La parte Android (download, verifiche con PackageManager, installazione) sta in Updater.kt.
 */

const val UPDATE_URL = "https://github.com/lorenzomp7/UsageAI/releases/download/ultima-build/update-android.json"
const val UPDATE_APK_PREFIX = "https://github.com/lorenzomp7/UsageAI/releases/download/"
const val RELEASE_PAGE = "https://github.com/lorenzomp7/UsageAI/releases/tag/ultima-build"

/**
 * SHA-256 del certificato della chiave di firma segreta delle build pubblicate (la chiave sta nei Secrets
 * della repo, mai nel codice). Il workflow build-android legge questo valore per controllare l'APK firmato.
 */
const val SIGNING_CERT_SHA256 = "8dc88c68ef88df4aa499798ef711c6f8dbf8cd7145342bda69efa502de5a6f14"

/** Certificato di android/app/debug.keystore: le installazioni vecchie e le build di prova. */
const val DEBUG_CERT_SHA256 = "69570b662406159f270aeb94920ec6511fef351c964d5941d601bf9de5d0c2c0"

data class UpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val sha256: String,
    val apkUrl: String,
    val notes: String,
)

private val SHA256_HEX = Regex("^[0-9a-f]{64}$")

private fun JsonObject.text(k: String): String? =
    (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * Legge update-android.json. Null se: versionCode mancante o ≤ 0, sha256 non esadecimale da 64 cifre,
 * APK fuori dalle release della repo di UsageAI.
 */
fun parseUpdateInfo(json: String): UpdateInfo? {
    val o = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return null
    val vcRaw = o["versionCode"] as? JsonPrimitive ?: return null
    if (vcRaw.isString) return null
    val versionCode = vcRaw.longOrNull ?: return null
    if (versionCode <= 0L) return null
    val sha = o.text("sha256")?.lowercase() ?: return null
    if (!SHA256_HEX.matches(sha)) return null
    val apk = o.text("apk") ?: return null
    if (!apk.startsWith(UPDATE_APK_PREFIX, ignoreCase = true) || apk.contains("..")) return null
    return UpdateInfo(
        versionCode = versionCode,
        versionName = o.text("versionName") ?: "",
        sha256 = sha,
        apkUrl = apk,
        notes = (o.text("notes") ?: "").take(300),
    )
}

fun isNewer(info: UpdateInfo, installedVersionCode: Long): Boolean = info.versionCode > installedVersionCode

/** Una sola notifica per versione. */
fun shouldNotify(info: UpdateInfo, lastNotifiedVersionCode: Long): Boolean = info.versionCode > lastNotifiedVersionCode

fun toHex(bytes: ByteArray): String {
    val sb = StringBuilder(bytes.size * 2)
    for (b in bytes) {
        val v = b.toInt() and 0xff
        sb.append("0123456789abcdef"[v shr 4])
        sb.append("0123456789abcdef"[v and 0x0f])
    }
    return sb.toString()
}

fun sha256Hex(bytes: ByteArray): String = toHex(MessageDigest.getInstance("SHA-256").digest(bytes))

/** Confronto senza distinzione maiuscole/minuscole; un valore vuoto o corto non va mai bene. */
fun digestMatches(expectedHex: String, actualHex: String): Boolean =
    expectedHex.length == 64 && expectedHex.equals(actualHex, ignoreCase = true)

/**
 * Firma accettata se l'APK è firmato con il certificato fissato di UsageAI e ha almeno un certificato
 * in comune con l'app installata (impronte SHA-256 dei certificati). Finché la chiave resta segreta il
 * controllo scarta file corrotti o sbagliati e anche APK costruiti ad arte.
 */
fun signerAccepted(archive: Set<String>, installed: Set<String>, pinned: String = SIGNING_CERT_SHA256): Boolean {
    val a = archive.map { it.lowercase() }.toSet()
    val i = installed.map { it.lowercase() }.toSet()
    return pinned.lowercase() in a && a.intersect(i).isNotEmpty()
}

/**
 * L'app installata è firmata con un'altra chiave (es. le installazioni vecchie firmate con debug.keystore)?
 * Allora Android non installerebbe l'aggiornamento sopra: serve una reinstallazione manuale, una volta sola.
 * Con impronte sconosciute (insieme vuoto) non si decide nulla: ci pensano le verifiche dopo il download.
 */
fun needsReinstall(installed: Set<String>, pinned: String = SIGNING_CERT_SHA256): Boolean =
    installed.isNotEmpty() && pinned.lowercase() !in installed.map { it.lowercase() }.toSet()
