package io.github.lorenzomp7.usageai

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal

/**
 * Mod. 29: «Accedi», «Codice», «Incolla» e «Cancella» (anche degli account in più) chiedono l'impronta o il PIN del
 * telefono, con il BiometricPrompt di sistema (nessuna libreria). Spenta di default; le percentuali restano visibili.
 * Lo sblocco vale finché l'app resta in primo piano: MainActivity.onStop lo azzera (D16).
 * Chiave propria nel file «usageai» (Store.kt non cambia per questo); nessuna credenziale qui.
 */
object CredenzialiProtette {
    private const val KEY_ON = "cred_protect_on"

    /** Fino a quando (ms) lo sblocco vale; 0 = bloccato. Solo in memoria. */
    @Volatile
    var unlockedUntil: Long = 0L

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("usageai", Context.MODE_PRIVATE)

    fun on(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, false)

    fun setOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ON, on).apply()
    }

    /** Vero se il telefono ha un blocco schermo (PIN, sequenza o password): senza, la protezione non si accende. */
    fun deviceSecure(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    fun unlocked(now: Long = System.currentTimeMillis()): Boolean = now < unlockedUntil

    /**
     * Chiede impronta (anche «debole») o PIN del telefono e, se confermato, chiama [ok] sul thread principale.
     * Annullato o fallito: non succede niente.
     */
    fun richiedi(activity: Activity, ok: () -> Unit) {
        val builder = BiometricPrompt.Builder(activity)
            .setTitle("UsageAI")
            .setSubtitle("Conferma per vedere o cambiare le credenziali")
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
        } else {
            // Android 10: l'unico modo per accettare anche il PIN (deprecato dall'API 30).
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        }
        builder.build().authenticate(CancellationSignal(), activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    if (!activity.isFinishing && !activity.isDestroyed) ok()
                }
            })
    }
}
