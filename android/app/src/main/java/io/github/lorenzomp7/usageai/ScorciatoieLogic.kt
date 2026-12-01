package io.github.lorenzomp7.usageai

import java.time.Instant

/**
 * Logica pura delle scorciatoie dinamiche (mod. 27): quali servizi mettere nella pressione lunga sull'icona.
 * Niente Android: si prova con JUnit (ContiSuperficiTest). «Il più critico» arriva solo da Critical.kt.
 */

/**
 * I servizi delle [max] finestre più critiche (solo righe con percentuale), dal più critico, senza doppioni.
 * Le finestre degli account in più hanno il servizio come provider: contano per il loro servizio.
 */
fun shortcutProviders(windows: List<UsageWindow>, now: Instant, max: Int = 3): List<String> {
    if (max <= 0) return emptyList()
    return criticalFirst(windows.filter { !it.isInfo }, now).map { it.provider }.distinct().take(max)
}
