package io.github.lorenzomp7.usageai

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/*
 * Rev. 6 (A2): logica pura del rinnovo dei token OAuth (Codex, Grok), senza Android, provata con JUnit.
 */

/**
 * Rinnovo del token e salvataggio come un'unica operazione: annullare il controllo a metà (tocco sul widget,
 * schermata chiusa) non perde il token ruotato. Senza questo il refresh token vecchio è già consumato dal server e
 * quello nuovo andrebbe buttato: al controllo dopo «Accesso scaduto».
 */
suspend fun <T> rinnovaSenzaAnnullare(rinnova: suspend () -> T, salva: (T) -> Unit): T =
    withContext(NonCancellable) { rinnova().also(salva) }
