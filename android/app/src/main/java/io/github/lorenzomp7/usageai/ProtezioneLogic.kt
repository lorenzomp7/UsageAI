package io.github.lorenzomp7.usageai

/**
 * Logica pura della protezione delle credenziali (mod. 29), senza Android: si prova con JUnit (ContiSuperficiTest).
 * Vero se la protezione è accesa ma il telefono non ha più un blocco schermo: non può funzionare, quindi va spenta
 * (preferenza e casella), non solo segnalata.
 */
fun protezioneDaSpegnere(on: Boolean, deviceSecure: Boolean): Boolean = on && !deviceSecure
