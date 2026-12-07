package io.github.lorenzomp7.usageai

import java.time.Duration
import java.time.Instant

/**
 * Saldi prepagati (mod. 14) e crediti in scadenza (mod. 52): logica pura, senza Android.
 * È la stessa dell'app Windows: windows/usageai/saldi.py.
 */

/**
 * «4,20 $» per USD, altrimenti la sigla della valuta: «30,00 CNY». Rev. 6, S6: centesimi arrotondati mezzo per
 * eccesso sul numero decimale (la forma breve del Double, come Decimal in saldi.py): 0,125 → 0,13; 1,005 → 1,01;
 * −0,125 → −0,13; mai «-0,00».
 */
fun moneyText(v: Double, currency: String): String {
    val n = if (v.isFinite()) {
        java.math.BigDecimal(v.toString()).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString().replace('.', ',')
    } else "%.2f".format(java.util.Locale.US, v).replace('.', ',')
    val c = currency.trim().uppercase()
    return if (c == "USD" || c.isEmpty()) "$n $" else "$n $c"
}

/** Saldo sotto la soglia (nella valuta del saldo): la riga diventa arancione (Android) o ha «⚠» (Windows). */
fun isLowBalance(w: UsageWindow, threshold: Double): Boolean = w.amount != null && w.amount < threshold

/** Tempo che manca a [target]: «tra 2 g 5 h», «tra 5 h 10 min», «tra 10 min» (minuti per difetto). */
fun inText(target: Instant, now: Instant): String {
    val minutes: Long = maxOf(0L, Duration.between(now, target).toMinutes())
    val d: Long = minutes / 1440
    val h: Long = minutes % 1440 / 60
    val m: Long = minutes % 60
    return when {
        d > 0 -> if (h > 0) "tra $d g $h h" else "tra $d g"
        h > 0 -> if (m > 0) "tra $h h $m min" else "tra $h h"
        else -> "tra $m min"
    }
}

/** Mod. 52: l'avviso dei crediti in scadenza arriva quando mancano al massimo 72 ore (3 giorni). */
const val EXPIRY_ALERT_HOURS = 72L

/**
 * Avviso per una riga informativa con una scadenza ([UsageWindow.expiresAt], oggi i crediti di Perplexity):
 * scadenza nel futuro e a [EXPIRY_ALERT_HOURS] ore o meno, non ancora avvisata. La chiave dell'avviso è
 * «<chiave della riga>:<scadenza in secondi>», la stessa che finisce nell'insieme [notified].
 */
fun expiryAlert(w: UsageWindow, now: Instant, notified: Set<String>): Alert? {
    val exp: Instant = w.expiresAt ?: return null
    if (!w.isInfo || !exp.isAfter(now) || exp.isAfter(now.plus(Duration.ofHours(EXPIRY_ALERT_HOURS)))) return null
    val key = "${w.key}:${exp.epochSecond}"
    if (key in notified) return null
    val name: String = PROVIDER_NAMES[w.provider] ?: w.provider
    return Alert(key, "$name: ${w.label.replaceFirstChar { it.lowercase() }}",
        "${w.note} (${inText(exp, now)}). Usali prima che scadano.")
}

/**
 * Avvisi dei crediti in scadenza di un controllo e nuovo insieme delle chiavi già avvisate. Le chiavi con la
 * scadenza passata escono dall'insieme anche con l'avviso spento; spento = nessun avviso.
 */
fun expiryAlerts(windows: List<UsageWindow>, now: Instant, enabled: Boolean, notified: Set<String>): Pair<List<Alert>, Set<String>> {
    val kept: Set<String> = notified.filter { k ->
        val exp: Long? = k.substringAfterLast(':').toLongOrNull()
        exp != null && exp > now.epochSecond
    }.toSet()
    if (!enabled) return emptyList<Alert>() to kept
    val alerts: List<Alert> = windows.mapNotNull { expiryAlert(it, now, kept) }.distinctBy { it.key }
    return alerts to (kept + alerts.map { it.key })
}


/**
 * Mod. 50: un avviso per proprietario («copilot», «copilot:@2») quando compare la riga «Uso aggiuntivo in corso»
 * (chiave «copilot:overage» o «copilot:@N:overage»); si riattiva quando la riga sparisce (mese nuovo). Nel nuovo
 * insieme restano i proprietari con la riga adesso e quelli già avvisati senza nessuna riga di Copilot in questa
 * lettura (lettura fallita, app appena avviata), ma solo se sono ancora in [configured] (Copilot e i suoi account
 * configurati e accesi): un account tolto o Copilot spento escono, così un account che riprende lo stesso numero,
 * o Copilot riacceso, avvisa di nuovo. [configured] null = elenco non noto, si tengono tutti. Esce anche chi ha
 * righe di Copilot ma non la riga «overage». Non critico: nelle ore di silenzio va in coda.
 * Come copilot_overage_alerts in saldi.py.
 */
fun copilotOverageAlerts(
    windows: List<UsageWindow>, notified: Set<String>, configured: Set<String>? = null,
): Pair<List<Alert>, Set<String>> {
    val alerts = mutableListOf<Alert>()
    val adesso = linkedSetOf<String>()
    val letti = mutableSetOf<String>()   // proprietari con almeno una riga di Copilot in questa lettura
    for (w in windows) {
        if (w.provider != "copilot") continue
        val owner = windowOwner(w)
        letti += owner
        if (w.key != "$owner:overage" || !adesso.add(owner)) continue
        if (owner in notified) continue
        val name: String = PROVIDER_NAMES["copilot"] ?: "Copilot"
        val account: String = if (owner != "copilot" && " · " in w.label) w.label.substringBeforeLast(" · ") else ""
        val title = if (account.isNotEmpty()) "$name · $account: oltre i crediti compresi" else "$name: oltre i crediti compresi"
        val nota = (w.note ?: "Crediti oltre i compresi").trim()
        alerts += Alert("$owner:overage", title, "$nota. Da qui l'uso in più si paga a parte, se hai un budget su GitHub.")
    }
    return alerts to (adesso + notified.filter { it !in letti && (configured == null || it in configured) })
}

/**
 * Rev. 7 (M4, D46): fra le credenziali cambiate prima di un controllo (Store.credentialChanged) quelle di Copilot e dei
 * suoi account. Una credenziale di Copilot cambiata (anche incollata uguale) conta come un account nuovo: esce dai già
 * avvisati «oltre i crediti», come forget_provider su Windows. L'app non sa da quale account viene un token.
 */
fun copilotCredenzialiCambiate(changed: Set<String>): Set<String> = changed.filterTo(linkedSetOf()) { accountBase(it) == "copilot" }
