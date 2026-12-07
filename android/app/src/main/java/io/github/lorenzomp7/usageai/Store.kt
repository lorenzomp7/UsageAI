package io.github.lorenzomp7.usageai

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.concurrent.withLock

/**
 * Impostazioni e stato in SharedPreferences; le credenziali cifrate con una chiave del Keystore.
 * Mod. 20 e 60 (D13): con [accountTag] (es. «@2») cache e token rinnovati di un servizio vanno nelle chiavi
 * dell'account in più («claude:@2»), così non toccano quelli del principale. Senza tag tutto come prima.
 */
class Store(context: Context, private val accountTag: String? = null) {
    private val prefs = context.applicationContext.getSharedPreferences("usageai", Context.MODE_PRIVATE)

    /** Chiave del servizio per questo Store: «claude» per il principale, «claude:@2» per un account in più. */
    private fun scoped(provider: String): String = scopedKey(provider, accountTag)

    /** Rev. 7 (M1): id del servizio con l'account di questo Store («codex», «codex:@2»), per i token in sospeso. */
    fun scopedId(provider: String): String = scoped(provider)

    init {
        // Versione 1 (solo Claude): il sessionKey era salvato in "session_key_enc".
        prefs.getString("session_key_enc", null)?.let { old ->
            if (!prefs.contains("cred_claude")) prefs.edit().putString("cred_claude", old).apply()
            prefs.edit().remove("session_key_enc").remove("last_json").apply()
        }
    }

    var settings: AlertSettings
        get() = AlertSettings(
            shortEnabled = prefs.getBoolean("short_on", true),
            longEnabled = prefs.getBoolean("long_on", true),
            thresholdsShort = intList(prefs.getString("t_short", null) ?: prefs.getString("t5h", null)) ?: listOf(80),
            thresholdsLong = intList(prefs.getString("t_long", null) ?: prefs.getString("tweek", null)) ?: listOf(50, 75, 90),
            paceEnabled = prefs.getBoolean("pace", true),
            paceMargin = prefs.getInt("pace_margin", 10),
            workDays = prefs.getInt("work_days", 7).takeIf { it in 4..7 } ?: 7,   // mod. 3
            dailyEnabled = prefs.getBoolean("daily", true),
            forecastEnabled = prefs.getBoolean("forecast", true),
            resetEnabled = prefs.getBoolean("reset_alert", false),
            unusedEnabled = prefs.getBoolean("unused_on", false),
            unusedLongHours = prefs.getInt("unused_long_h", 12),
            unusedLongPct = prefs.getInt("unused_long_pct", 40),
            unusedShortMinutes = prefs.getInt("unused_short_min", 60),
            unusedShortPct = prefs.getInt("unused_short_pct", 50),
        )
        set(v) {
            prefs.edit()
                .putBoolean("short_on", v.shortEnabled)
                .putBoolean("long_on", v.longEnabled)
                .putString("t_short", v.thresholdsShort.joinToString(","))
                .putString("t_long", v.thresholdsLong.joinToString(","))
                .putBoolean("pace", v.paceEnabled)
                .putInt("pace_margin", v.paceMargin)
                .putInt("work_days", v.workDays)
                .putBoolean("daily", v.dailyEnabled)
                .putBoolean("forecast", v.forecastEnabled)
                .putBoolean("reset_alert", v.resetEnabled)
                .putBoolean("unused_on", v.unusedEnabled)
                .putInt("unused_long_h", v.unusedLongHours)
                .putInt("unused_long_pct", v.unusedLongPct)
                .putInt("unused_short_min", v.unusedShortMinutes)
                .putInt("unused_short_pct", v.unusedShortPct)
                .apply()
        }

    var state: Map<String, WindowState>
        get() = stateFromJson(prefs.getString("state", null))
        set(v) { prefs.edit().putString("state", stateToJson(v)).apply() }

    /** Ultime finestre lette, di tutti i servizi (per schermata e widget). */
    var lastWindows: List<UsageWindow>
        get() = windowsFromJson(prefs.getString("last_windows", null))
        set(v) { prefs.edit().putString("last_windows", windowsToJson(v)).apply() }

    /** Ultimo errore per servizio. */
    var errors: Map<String, String>
        get() = mapFromJson(prefs.getString("errors", null))
        set(v) { prefs.edit().putString("errors", mapToJson(v)).apply() }

    var lastCheck: Long
        get() = prefs.getLong("last_check", 0L)
        set(v) { prefs.edit().putLong("last_check", v).apply() }

    /** Interruttore generale delle notifiche. */
    var notificationsEnabled: Boolean
        get() = prefs.getBoolean("notif_on", true)
        set(v) { prefs.edit().putBoolean("notif_on", v).apply() }

    /** Avviso quando l'accesso a un servizio scade. */
    var authAlertsEnabled: Boolean
        get() = prefs.getBoolean("auth_alerts_on", true)
        set(v) { prefs.edit().putBoolean("auth_alerts_on", v).apply() }

    /** Controllo automatico ogni 15 minuti in background. */
    var backgroundEnabled: Boolean
        get() = prefs.getBoolean("background_on", true)
        set(v) { prefs.edit().putBoolean("background_on", v).apply() }

    /** Servizi spenti: non vengono controllati, ma la credenziale resta. */
    var disabledServices: Set<String>
        get() = prefs.getStringSet("disabled_services", emptySet())?.toSet() ?: emptySet()
        set(v) { prefs.edit().putStringSet("disabled_services", v).apply() }

    fun isEnabled(service: String) = service !in disabledServices
    fun setEnabled(service: String, on: Boolean) {
        disabledServices = if (on) disabledServices - service else disabledServices + service
    }

    var authWarned: Set<String>
        get() = prefs.getStringSet("auth_warned_set", emptySet()) ?: emptySet()
        set(v) { prefs.edit().putStringSet("auth_warned_set", v).apply() }

    /** Rev. 6: la credenziale salvata, distinguendo «non decifrabile per sempre» da un errore passeggero del Keystore. */
    fun readCredential(provider: String): CredentialRead =
        readSavedCredential(prefs.getString("cred_$provider", null), ::keystoreSaysCorrupted) { Crypto.decrypt(it) }

    fun credential(provider: String): String? = (readCredential(provider) as? CredentialRead.Readable)?.value

    /** Rev. 6: errori passeggeri di fila nella lettura delle credenziali, per servizio o account («cred_fail_<id>»). */
    var credentialFailStreaks: Map<String, Int>
        get() = prefs.all.mapNotNull { (k, v) ->
            if (isFailStreakKey(k) && v is Int) k.removePrefix("cred_fail_") to v else null
        }.toMap()
        set(v) {
            val e = prefs.edit()
            prefs.all.keys.filter { isFailStreakKey(it) && it.removePrefix("cred_fail_") !in v }.forEach { e.remove(it) }
            for ((id, n) in v) e.putInt("cred_fail_$id", n)
            e.apply()
        }

    /** Revisione N4: istante (ms) del primo errore della serie, per servizio o account («cred_fail_since_<id>»). */
    var credentialFailSince: Map<String, Long>
        get() = prefs.all.mapNotNull { (k, v) ->
            if (k.startsWith(FAIL_SINCE) && v is Long) k.removePrefix(FAIL_SINCE) to v else null
        }.toMap()
        set(v) {
            val e = prefs.edit()
            prefs.all.keys.filter { it.startsWith(FAIL_SINCE) && it.removePrefix(FAIL_SINCE) !in v }.forEach { e.remove(it) }
            for ((id, t) in v) e.putLong("$FAIL_SINCE$id", t)
            e.apply()
        }

    private fun isFailStreakKey(k: String): Boolean = k.startsWith("cred_fail_") && !k.startsWith(FAIL_SINCE)

    /**
     * Mod. 42: ultimo tentativo fallito di leggere Gemini dalla pagina (ms, 0 = nessuno). Chiave «cache_gemini_…»:
     * con una credenziale nuova si cancella da sola (setCredential).
     */
    var geminiPageFailedAt: Long
        get() = prefs.getLong("cache_${scoped("gemini")}_page_failed_at", 0L)
        set(v) { prefs.edit().putLong("cache_${scoped("gemini")}_page_failed_at", v).apply() }

    /** Vero se il servizio ha una credenziale salvata, senza decifrarla (va bene sul thread principale). */
    fun hasCredential(provider: String): Boolean = prefs.contains("cred_$provider")

    fun setCredential(provider: String, value: String?) {
        val e = prefs.edit()
        if (value.isNullOrBlank()) e.remove("cred_$provider") else e.putString("cred_$provider", Crypto.encrypt(value.trim(), allowRegenerate = true))
        e.remove("cred_fail_$provider")   // rev. 6: credenziale nuova, serie degli errori azzerata
        e.remove("$FAIL_SINCE$provider")   // revisione N4: anche l'istante del primo errore
        // credenziale cambiata: dimentico cache, errori e finestre di quel servizio
        prefs.all.keys.filter { it.startsWith("cache_${provider}_") }.forEach { e.remove(it) }
        synchronized(CRED_LOCK) { e.apply() }   // revisione della rev. 7 (P1): come updateCredentialSe
        errors = errors - provider
        authWarned = authWarned - provider
        lastWindows = lastWindows.filter { windowOwner(it) != provider }   // mod. 20: solo le righe di quell'account
        // Forse è un altro account: il prossimo controllo dimentica l'ultimo consumo (mod. 4), dentro il suo Mutex.
        credentialChanged = credentialChanged + provider
    }

    /** Servizi con la credenziale cambiata, in attesa del prossimo controllo (UsageChecker). */
    var credentialChanged: Set<String>
        get() = prefs.getStringSet("cred_changed", emptySet())?.toSet() ?: emptySet()
        set(v) { prefs.edit().putStringSet("cred_changed", v).apply() }

    /** Ore di silenzio (mod. 38): di notte solo gli avvisi critici, gli altri in coda fino alla fine. */
    var quietHours: QuietHours
        get() = QuietHours(
            enabled = prefs.getBoolean("quiet_on", false),
            startHour = prefs.getInt("quiet_start", 23),
            endHour = prefs.getInt("quiet_end", 7),
        )
        set(v) {
            prefs.edit()
                .putBoolean("quiet_on", v.enabled)
                .putInt("quiet_start", v.startHour)
                .putInt("quiet_end", v.endHour)
                .apply()
        }

    /** Avvisi tenuti da parte durante le ore di silenzio (mod. 38). */
    var quietQueue: List<QueuedAlert>
        get() = queueFromJson(prefs.getString("quiet_queue", null))
        set(v) { prefs.edit().putString("quiet_queue", queueToJson(v)).apply() }

    /** «Silenzia fino al reset» (mod. 26): chiave della finestra -> resetsAt della finestra silenziata. */
    var mutedWindows: Map<String, String>
        get() = mapFromJson(prefs.getString("muted_windows", null))
        set(v) { prefs.edit().putString("muted_windows", mapToJson(v)).apply() }

    /** Revisione della rev. 7 (P1): testo cifrato salvato, senza decifrare; cambia a ogni setCredential (IV casuale). */
    fun credenzialeGrezza(provider: String): String? = prefs.getString("cred_${scoped(provider)}", null)

    /**
     * Sostituisce la credenziale (es. token rinnovato) senza dimenticare stato, errori e finestre, ma solo se il testo
     * cifrato salvato è ancora [attesa] (revisione della rev. 7, P1): un nuovo accesso fatto nel frattempo vince, e
     * una credenziale tolta (es. «Togli» un account) non ricompare. Dà il testo cifrato scritto, null se non scrive.
     */
    fun updateCredentialSe(provider: String, value: String, attesa: String?): String? {
        val key = "cred_${scoped(provider)}"
        // revisione N2: mai una chiave nuova dal controllo
        return aggiornaSeInvariata(CRED_LOCK, { prefs.getString(key, null) }, attesa, { Crypto.encrypt(value.trim(), allowRegenerate = false) }) {
            prefs.edit().putString(key, it).apply()
        }
    }

    /**
     * Account in più tolto (mod. 20 e 60): dimentica stato, errore, avviso di accesso scaduto, righe e avvisi in
     * coda delle ore di silenzio di [id] («claude:@2»), così un account aggiunto dopo con lo stesso numero non li
     * eredita. Da chiamare dentro il Mutex del controllo (UsageChecker.forgetAccount).
     */
    fun forgetAccount(id: String) {
        if (!isAccountId(id)) return
        state = withoutAccount(state, id)
        errors = withoutAccount(errors, id)
        authWarned = authWarned - id
        credentialFailStreaks = credentialFailStreaks - id   // rev. 6
        credentialFailSince = credentialFailSince - id   // revisione N4
        lastWindows = lastWindows.filter { windowOwner(it) != id }
        quietQueue = quietQueue.filter { !isAccountKey(it.key, id) }
    }

    fun cache(provider: String, key: String): String? = prefs.getString("cache_${scoped(provider)}_$key", null)
    fun setCache(provider: String, key: String, value: String?) {
        val k = "cache_${scoped(provider)}_$key"
        prefs.edit().apply { if (value == null) remove(k) else putString(k, value) }.apply()
    }

    private fun intList(s: String?): List<Int>? =
        if (s == null) null else s.split(',').mapNotNull { it.trim().toIntOrNull() }

    private companion object {
        /** Prefisso delle chiavi con l'istante del primo errore (revisione N4); inizia come «cred_fail_». */
        const val FAIL_SINCE = "cred_fail_since_"

        /** Revisione della rev. 7 (P1): scrittura delle credenziali (setCredential e updateCredentialSe), per tutti gli Store. */
        val CRED_LOCK = Any()
    }
}

/**
 * Rev. 6 (revisione N1): da Android 13 il Keystore dice, nella causa dell'eccezione, se la chiave è rovinata per
 * sempre (keystoreKeyCorrupted); prima, o senza quella causa, falso: decide il limite di controlli e tempo.
 */
private fun keystoreSaysCorrupted(e: Throwable): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    val k = e.cause as? android.security.KeyStoreException ?: return false
    return keystoreKeyCorrupted(k.isTransientFailure, k.isSystemError, k.requiresUserAuthentication(), k.numericErrorCode)
}

private object Crypto {
    private const val ALIAS = "usageai_session_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    /**
     * Revisione N3: un solo lock per cifrare, decifrare, caricare o creare la chiave e rigenerarla. setCredential
     * gira sull'I/O dalle schermate (rev. 7), updateCredentialSe e decrypt nel controllo: senza lock due rigenerazioni (o una
     * creazione «se manca») in parallelo lasciavano una credenziale cifrata con una chiave già sostituita.
     * Le operazioni del Keystore durano millisecondi.
     * Rev. 7 (M2, D44): lock equo, così un salvataggio dalla schermata (ora sull'I/O) non resta in coda dietro a una
     * serie di decifrature del controllo. La pausa di [KEY_RETRY_PAUSE_MS] e la rigenerazione restano dentro il lock:
     * fuori tornerebbe la race N3.
     */
    private val lock = java.util.concurrent.locks.ReentrantLock(true)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    /**
     * Rev. 6: con una chiave rotta (non si carica o invalidata) si riprova dopo una pausa breve e, solo se
     * [allowRegenerate] (l'utente rifà l'accesso: setCredential), si rigenera, così rifare l'accesso funziona.
     * Dal rinnovo di un token nel controllo (updateCredentialSe) mai: l'errore risale (revisione N2).
     */
    fun encrypt(plain: String, allowRegenerate: Boolean): String = lock.withLock {
        withKeyRecovery(allowRegenerate, { encryptOnce(plain) }, { Thread.sleep(KEY_RETRY_PAUSE_MS) }) {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
        }
    }

    private fun encryptOnce(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val out = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String = lock.withLock {
        val data = Base64.decode(encoded, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8)
    }
}
