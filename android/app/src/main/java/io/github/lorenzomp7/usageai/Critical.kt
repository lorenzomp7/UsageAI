package io.github.lorenzomp7.usageai

import java.time.Instant

/**
 * Punto unico per «la finestra più critica» (mod. 6). Lo usano il widget, il riquadro nelle Impostazioni
 * rapide (mod. 22) e il widget ad anello (mod. 23). Ordine: prima le finestre esaurite (% più alta prima),
 * poi quelle che al ritmo attuale finiscono prima del reset (la più vicina prima), poi le altre (% più alta
 * prima). A parità, l'ordine dei servizi (quelli sconosciuti in fondo) e poi l'ordine originale.
 * Come windows/usageai/critical.py.
 */
fun criticalFirst(windows: List<UsageWindow>, now: Instant): List<UsageWindow> {
    val order = PROVIDER_NAMES.keys.toList()
    fun pos(p: String): Int = order.indexOf(p).let { if (it < 0) Int.MAX_VALUE else it }
    fun category(w: UsageWindow, f: Forecast?): Int = when {
        w.utilization >= 100.0 -> 0
        f?.runsOutAt != null -> 1
        else -> 2
    }
    val cmp = Comparator<Pair<UsageWindow, Forecast?>> { a, b ->
        val ca: Int = category(a.first, a.second)
        val cb: Int = category(b.first, b.second)
        var r: Int = ca.compareTo(cb)
        if (r == 0) {
            r = if (ca == 1) {
                val ta: Instant = a.second?.runsOutAt ?: Instant.MAX
                val tb: Instant = b.second?.runsOutAt ?: Instant.MAX
                ta.compareTo(tb)
            } else {
                b.first.utilization.compareTo(a.first.utilization)
            }
        }
        if (r == 0) r = pos(a.first.provider).compareTo(pos(b.first.provider))
        r
    }
    // sortedWith è stabile: a parità resta l'ordine originale.
    return windows.filter { !it.isInfo }
        .map { w -> Pair<UsageWindow, Forecast?>(w, forecast(w, now)) }
        .sortedWith(cmp)
        .map { it.first }
}

/** La finestra più critica fra tutte, o null. */
fun mostCritical(windows: List<UsageWindow>, now: Instant): UsageWindow? = criticalFirst(windows, now).firstOrNull()

/** La finestra più critica di un solo servizio, o null. */
fun mostCriticalOf(provider: String, windows: List<UsageWindow>, now: Instant): UsageWindow? =
    mostCritical(windows.filter { it.provider == provider }, now)

/** Motivo breve da mostrare sotto la riga («esaurita», «finisce prima del reset») o null. */
fun criticalReason(w: UsageWindow, now: Instant): String? = when {
    w.utilization >= 100.0 -> "esaurita"
    forecast(w, now)?.runsOutAt != null -> "finisce prima del reset"
    else -> null
}
