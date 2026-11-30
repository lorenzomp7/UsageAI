package io.github.lorenzomp7.usageai

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class UpdateException(message: String) : Exception(message)

/**
 * Aggiornamento dall'app (mod. 35): legge update-android.json della release «ultima-build» all'apertura
 * e ogni 24 ore, notifica una volta per versione; l'installazione parte solo dal pulsante nell'app.
 * Prima di installare: SHA-256 uguale a quello pubblicato, stesso pacchetto, versionCode atteso e firma
 * con la chiave segreta di UsageAI, uguale a quella dell'app installata. Finché la chiave resta segreta
 * questi controlli proteggono da file corrotti o sbagliati e anche da APK costruiti ad arte.
 */
object Updater {
    const val EXTRA_UPDATE = "usageai.update"
    private const val PREFS = "usageai_update"
    private const val WORK = "update_check"
    private const val MAX_APK_BYTES = 100L * 1024L * 1024L

    const val MSG_SHA = "L'APK scaricato non corrisponde a quello pubblicato (SHA-256 diverso): aggiornamento annullato."
    const val MSG_SIGNATURE = "La firma dell'APK non è quella di UsageAI: aggiornamento annullato."
    const val MSG_NO_SIGNATURE = "Impossibile verificare la firma dell'APK: aggiornamento annullato."
    const val MSG_DOWNLOAD = "Download non riuscito: riprova più tardi."
    const val MSG_VERSION = "L'APK scaricato non è la versione attesa: aggiornamento annullato."

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Controllo una volta al giorno, solo con la rete. */
    fun schedule(context: Context) {
        val req = PeriodicWorkRequestBuilder<UpdateWorker>(24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    @Suppress("DEPRECATION")
    private fun ownPackage(context: Context, flags: Int): PackageInfo {
        val pm = context.packageManager
        return if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageInfo(context.packageName, flags)
        }
    }

    fun installedVersionCode(context: Context): Long = ownPackage(context, 0).longVersionCode

    fun installedVersionName(context: Context): String = ownPackage(context, 0).versionName ?: ""

    /** Impronte SHA-256 dei certificati di firma; null se Android non le fornisce. */
    private fun signers(info: PackageInfo?): Set<String>? {
        val signing = info?.signingInfo ?: return null
        val sigs: Array<Signature>? =
            if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        if (sigs == null || sigs.isEmpty()) return null
        return sigs.map { sha256Hex(it.toByteArray()) }.toSet()
    }

    private fun installedSigners(context: Context): Set<String> =
        signers(ownPackage(context, PackageManager.GET_SIGNING_CERTIFICATES)) ?: emptySet()

    /**
     * Vero se questa installazione è firmata con un'altra chiave (es. debug.keystore delle versioni vecchie):
     * Android non installerebbe l'aggiornamento sopra, serve una reinstallazione manuale una volta sola.
     */
    fun installedNeedsReinstall(context: Context): Boolean = try {
        needsReinstall(installedSigners(context))
    } catch (e: Exception) {
        false
    }

    @Suppress("DEPRECATION")
    private fun archivePackage(context: Context, file: File): PackageInfo? {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        return if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageArchiveInfo(file.absolutePath, flags)
        }
    }

    /** Legge update-android.json. Lancia un'eccezione con un messaggio leggibile se non ci riesce. */
    suspend fun fetchInfo(context: Context): UpdateInfo {
        val r = Http(context).get(UPDATE_URL, mapOf("Accept" to "application/json", "Cache-Control" to "no-cache"))
        if (r.status != 200) throw UpdateException("risposta HTTP ${r.status}")
        return parseUpdateInfo(r.body) ?: throw UpdateException("descrizione della versione non valida")
    }

    /**
     * Restituisce la versione nuova, o null se quella installata è già l'ultima.
     * Con [notify] manda la notifica, una volta per versione.
     */
    suspend fun check(context: Context, notify: Boolean = true): UpdateInfo? {
        val info = fetchInfo(context)
        val p = prefs(context)
        p.edit().putLong("last_check_ms", System.currentTimeMillis()).apply()
        if (!isNewer(info, installedVersionCode(context))) return null
        if (notify && shouldNotify(info, p.getLong("notified_version_code", 0L))) {
            Notifier.update(context, info)
            p.edit().putLong("notified_version_code", info.versionCode).apply()
        }
        return info
    }

    /** Vero se la finestra di aggiornamento per questa versione non è ancora stata mostrata. */
    fun dialogPending(context: Context, info: UpdateInfo): Boolean =
        shouldNotify(info, prefs(context).getLong("shown_version_code", 0L))

    /** Finestra mostrata: per questa versione niente più finestra né notifica. */
    fun markDialogShown(context: Context, info: UpdateInfo) {
        val p = prefs(context)
        val e = p.edit()
        if (info.versionCode > p.getLong("shown_version_code", 0L)) e.putLong("shown_version_code", info.versionCode)
        if (info.versionCode > p.getLong("notified_version_code", 0L)) e.putLong("notified_version_code", info.versionCode)
        e.apply()
    }

    /** Scarica l'APK in cache (massimo 100 MB) calcolando lo SHA-256, poi fa tutte le verifiche. */
    suspend fun download(context: Context, info: UpdateInfo): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates")
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }          // gli APK vecchi non servono più
        val file = File(dir, "UsageAI-${info.versionCode}.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val conn = URL(info.apkUrl).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 20_000
                conn.readTimeout = 60_000
                conn.instanceFollowRedirects = true
                if (conn.responseCode != 200) throw UpdateException(MSG_DOWNLOAD)
                if (conn.contentLengthLong > MAX_APK_BYTES) throw UpdateException(MSG_DOWNLOAD)
                DigestInputStream(conn.inputStream, digest).use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_APK_BYTES) throw UpdateException(MSG_DOWNLOAD)
                            out.write(buf, 0, n)
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: UpdateException) {
            file.delete()
            throw e
        } catch (e: IOException) {
            file.delete()
            throw UpdateException(MSG_DOWNLOAD)
        }
        if (!digestMatches(info.sha256, toHex(digest.digest()))) {
            file.delete()
            throw UpdateException(MSG_SHA)
        }
        verify(context, file, info)
        file
    }

    private fun verify(context: Context, file: File, info: UpdateInfo) {
        val archive = archivePackage(context, file)
        val archiveSigners = signers(archive)
        if (archive == null || archiveSigners == null) {
            file.delete()
            throw UpdateException(MSG_NO_SIGNATURE)
        }
        val installedCode = installedVersionCode(context)
        if (archive.packageName != context.packageName ||
            archive.longVersionCode != info.versionCode ||
            archive.longVersionCode <= installedCode
        ) {
            file.delete()
            throw UpdateException(MSG_VERSION)
        }
        if (!signerAccepted(archiveSigners, installedSigners(context))) {
            file.delete()
            throw UpdateException(MSG_SIGNATURE)
        }
    }

    /** Passa l'APK verificato a PackageInstaller; Android chiede poi conferma all'utente. */
    suspend fun install(context: Context, file: File): Unit = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(file.length())
        val sessionId = installer.createSession(params)
        val session = installer.openSession(sessionId)
        try {
            file.inputStream().use { input ->
                session.openWrite("UsageAI.apk", 0, file.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            // FLAG_MUTABLE serve: il sistema aggiunge EXTRA_STATUS all'Intent (esplicito, quindi permesso).
            var flags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= 31) flags = flags or PendingIntent.FLAG_MUTABLE
            val intent = Intent(context, InstallResultReceiver::class.java).setPackage(context.packageName)
            val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
            session.commit(pending.intentSender)
        } catch (e: Exception) {
            runCatching { session.abandon() }
            throw UpdateException("Installazione non riuscita: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            session.close()
        }
    }
}

/** Controllo periodico (24 h): solo la notifica, mai l'installazione. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        try {
            Updater.check(applicationContext)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // rete assente o release in aggiornamento: si riprova al prossimo giro
        }
        return Result.success()
    }
}

/**
 * Esito di PackageInstaller: apre la conferma di Android o mostra l'errore. Se l'app non è in primo piano
 * Android non lascia aprire la conferma: allora arriva una notifica che la apre al tocco.
 */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = confirmIntent(intent) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (!inForeground()) {
                    Notifier.installConfirm(context, confirm)
                    return
                }
                try {
                    context.startActivity(confirm)
                } catch (e: Exception) {
                    Notifier.installConfirm(context, confirm)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "errore $status"
                Toast.makeText(context, "Installazione non riuscita: $msg", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun inForeground(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    // La versione tipizzata di getParcelableExtra ha un difetto su Android 13: si usa da Android 14.
    private fun confirmIntent(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 34) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        else legacyIntent(intent)

    @Suppress("DEPRECATION")
    private fun legacyIntent(intent: Intent): Intent? = intent.getParcelableExtra(Intent.EXTRA_INTENT)
}
