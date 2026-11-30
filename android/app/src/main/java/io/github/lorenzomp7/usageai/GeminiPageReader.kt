package io.github.lorenzomp7.usageai

import android.content.Context
import java.time.Instant

/**
 * Mod. 42: Gemini di riserva. Se la query interna non va (firma cambiata), legge il testo della pagina
 * gemini.google.com/usage in una WebView invisibile, solo con i cookie che l'utente ha già incollato, e lo
 * interpreta con [parseGeminiPage]. I cookie si cancellano dalla WebView subito dopo. Solo Android.
 *
 * `import android.content.Context` serve allo script locale dei test: i file con Http restano fuori dalla
 * compilazione senza Android.
 */
object GeminiPageReader {
    /** hl=en: tentativo per avere i titoli inglesi della pagina (da verificare). */
    private const val URL = "https://gemini.google.com/usage?hl=en"

    /**
     * Finestre lette dalla pagina; null se la pagina non si è caricata (niente rete, tempo scaduto) o è finita
     * altrove (es. consent.google.com): allora resta l'errore della query.
     */
    suspend fun read(http: Http, credential: String, now: Instant): List<UsageWindow>? {
        val cookies = cookieHeader(credential, "__Secure-1PSID").split(";").map { it.trim() }.filter { '=' in it }
        val (text, finalUrl) = http.pageText(URL, "https://gemini.google.com", cookies, ::geminiPageReady) ?: return null
        if (geminiPageNeedsLogin(finalUrl)) throw AuthException("Accesso a Gemini scaduto: copia di nuovo i cookie.")
        if (geminiPageElsewhere(finalUrl)) return null
        return parseGeminiPage(text, now)
    }
}
