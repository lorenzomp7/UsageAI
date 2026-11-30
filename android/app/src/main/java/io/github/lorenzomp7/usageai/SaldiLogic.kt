package io.github.lorenzomp7.usageai

/**
 * Saldi prepagati (mod. 14) e crediti in scadenza (mod. 52): logica pura, senza Android.
 * È la stessa dell'app Windows: windows/usageai/saldi.py.
 */

/** «4,20 $» per USD, altrimenti la sigla della valuta: «30,00 CNY». */
fun moneyText(v: Double, currency: String): String {
    val n = "%.2f".format(java.util.Locale.US, v).replace('.', ',')
    val c = currency.trim().uppercase()
    return if (c == "USD" || c.isEmpty()) "$n $" else "$n $c"
}

/** Saldo sotto la soglia (nella valuta del saldo): la riga diventa arancione (Android) o ha «⚠» (Windows). */
fun isLowBalance(w: UsageWindow, threshold: Double): Boolean = w.amount != null && w.amount < threshold
