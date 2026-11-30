package io.github.lorenzomp7.usageai

import java.time.Instant

/**
 * Punto unico per «la finestra più critica» (mod. 6). Lo usano il widget, il riquadro nelle Impostazioni
 * rapide (mod. 22) e il widget ad anello (mod. 23). Ordine provvisorio: % più alta, a parità l'ordine dei
 * servizi. Il branch usageai-previsione cambia solo i corpi di criticalFirst e criticalReason: nomi e firme restano.
 */
@Suppress("UNUSED_PARAMETER")
fun criticalFirst(windows: List<UsageWindow>, now: Instant): List<UsageWindow> {
    val order = PROVIDER_NAMES.keys.toList()
    fun pos(p: String): Int = order.indexOf(p).let { if (it < 0) Int.MAX_VALUE else it }
    return windows.filter { !it.isInfo }
        .sortedWith(compareByDescending<UsageWindow> { it.utilization }.thenBy { pos(it.provider) })
}

/** La finestra più critica fra tutte, o null. */
fun mostCritical(windows: List<UsageWindow>, now: Instant): UsageWindow? = criticalFirst(windows, now).firstOrNull()

/** La finestra più critica di un solo servizio, o null. */
fun mostCriticalOf(provider: String, windows: List<UsageWindow>, now: Instant): UsageWindow? =
    mostCritical(windows.filter { it.provider == provider }, now)

/** Motivo breve da mostrare sotto la riga («esaurita», «finisce prima del reset») o null. */
@Suppress("UNUSED_PARAMETER")
fun criticalReason(w: UsageWindow, now: Instant): String? = if (w.utilization >= 100.0) "esaurita" else null
