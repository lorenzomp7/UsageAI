package io.github.lorenzomp7.usageai

import android.content.Context

/**
 * Impostazioni dei saldi (mod. 14 e 52), fuori da Store: stesso file di preferenze «usageai», chiavi proprie.
 * Qui non ci sono credenziali (quelle restano in Store, cifrate con il Keystore).
 */
object SaldiPrefs {
    private const val LOW = "balance_low"
    private const val DEFAULT_LOW = 5.0

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("usageai", Context.MODE_PRIVATE)

    /** Soglia del saldo basso (nella valuta del saldo): un numero finito da 0 a 10000, altrimenti 5. */
    fun lowThreshold(context: Context): Double =
        prefs(context).getString(LOW, null)?.trim()?.replace(',', '.')?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it in 0.0..10000.0 } ?: DEFAULT_LOW

    fun setLowThreshold(context: Context, value: Double) {
        prefs(context).edit().putString(LOW, value.toString()).apply()
    }

    /** La soglia come si scrive nel campo: «5», «2,5». */
    fun lowThresholdText(context: Context): String {
        val v = lowThreshold(context)
        return if (v == Math.floor(v)) v.toLong().toString() else v.toString().replace('.', ',')
    }
}
