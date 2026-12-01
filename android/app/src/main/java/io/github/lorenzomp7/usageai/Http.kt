package io.github.lorenzomp7.usageai

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

/**
 * Richieste HTTP per tutti i servizi.
 *
 * Se un sito risponde con una pagina HTML (di solito la verifica anti-bot di Cloudflare) e la
 * richiesta usa i cookie della WebView, la ripete dentro una WebView invisibile, che per il sito
 * è un browser vero.
 */
class Http(private val context: Context) {
    class Resp(val status: Int, val body: String)

    suspend fun webViewCookies(url: String): String = withContext(Dispatchers.Main) {
        CookieManager.getInstance().getCookie(url) ?: ""
    }

    suspend fun setWebViewCookie(url: String, cookie: String) = withContext(Dispatchers.Main) {
        CookieManager.getInstance().setCookie(url, cookie)
        CookieManager.getInstance().flush()
    }

    private suspend fun userAgent(): String = withContext(Dispatchers.Main) { WebSettings.getDefaultUserAgent(context) }

    /**
     * GET semplice. Non lancia per i codici HTTP, solo per la rete. [timeoutMs] vale per la connessione e per
     * ogni lettura; con [diag] falso la richiesta non va nel registro diagnostico (stato dei servizi, mod. 8).
     */
    suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int = 20_000, diag: Boolean = true): Resp =
        request("GET", url, headers, null, timeoutMs, diag)

    /** POST con corpo (JSON o modulo). Non lancia per i codici HTTP, solo per la rete. */
    suspend fun post(url: String, headers: Map<String, String>, body: String, contentType: String): Resp =
        request("POST", url, headers + ("Content-Type" to contentType), body)

    /** POST con corpo binario (protobuf). Risposta in byte; nel registro diagnostico solo «(binario, N byte)». */
    suspend fun postBytes(url: String, headers: Map<String, String>, body: ByteArray, contentType: String): Pair<Int, ByteArray> {
        val ua = userAgent()
        return withContext(Dispatchers.IO) {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 20_000
                conn.readTimeout = 20_000
                conn.instanceFollowRedirects = true
                conn.requestMethod = "POST"
                conn.setRequestProperty("User-Agent", ua)
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                conn.setRequestProperty("Content-Type", contentType)
                conn.doOutput = true
                conn.outputStream.use { it.write(body) }
                val status = conn.responseCode
                val stream = if (status >= 400) conn.errorStream else conn.inputStream
                val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
                // Mai i byte nel registro: un corpo binario può contenere identificativi non mascherabili.
                DiagLog.http(context, url, status, "(binario, ${bytes.size} byte)")
                status to bytes
            } catch (e: IOException) {
                DiagLog.network(context, url, e.javaClass.simpleName)
                throw ApiException("Rete non disponibile")
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * Mod. 53: POST gRPC-web (grok.com) con [timeoutMs] per la connessione e per ogni lettura. Non lancia per i codici
     * HTTP, solo per la rete. Restituisce anche grpc-status e grpc-message delle intestazioni (risposta «solo trailer»).
     * Nel registro diagnostico solo «(binario, N byte)»: mai i byte né le intestazioni (contengono il token).
     */
    suspend fun postGrpcWeb(url: String, headers: Map<String, String>, body: ByteArray, timeoutMs: Int): GrpcWebResp {
        val ua = userAgent()
        return withContext(Dispatchers.IO) {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.instanceFollowRedirects = true
                conn.requestMethod = "POST"
                conn.setRequestProperty("User-Agent", ua)
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                conn.doOutput = true
                conn.outputStream.use { it.write(body) }
                val status = conn.responseCode
                val stream = if (status >= 400) conn.errorStream else conn.inputStream
                val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
                DiagLog.http(context, url, status, "(binario, ${bytes.size} byte)")
                GrpcWebResp(status, bytes, conn.getHeaderField("grpc-status"), conn.getHeaderField("grpc-message"))
            } catch (e: IOException) {
                DiagLog.network(context, url, e.javaClass.simpleName)
                throw ApiException("Rete non disponibile")
            } finally {
                conn.disconnect()
            }
        }
    }

    private suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?,
                                timeoutMs: Int = 20_000, diag: Boolean = true): Resp {
        val ua = userAgent()
        return withContext(Dispatchers.IO) {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.instanceFollowRedirects = true
                conn.requestMethod = method
                conn.setRequestProperty("User-Agent", ua)
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                if (body != null) {
                    conn.doOutput = true
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val status = conn.responseCode
                val stream = if (status >= 400) conn.errorStream else conn.inputStream
                val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                if (diag) DiagLog.http(context, url, status, text)   // mod. 41: registro diagnostico, già mascherato
                Resp(status, text)
            } catch (e: IOException) {
                if (diag) DiagLog.network(context, url, e.javaClass.simpleName)   // mod. 41: solo il nome dell'errore
                throw ApiException("Rete non disponibile")
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * GET che si aspetta dati. Con [webViewFallback] una risposta HTML viene ripetuta nella WebView
     * (che manda i suoi cookie; [headers] senza "Cookie" vengono aggiunti alla richiesta).
     */
    suspend fun fetch(url: String, headers: Map<String, String>, webViewFallback: Boolean): Resp {
        val r = get(url, headers)
        if (webViewFallback && r.body.trimStart().startsWith("<")) {
            webViewGet(url, headers - "Cookie")?.let {
                DiagLog.http(context, url, 200, it)   // mod. 41: risposta letta nella WebView
                return Resp(200, it)
            }
        }
        return r
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun webViewGet(url: String, headers: Map<String, String>): String? = withContext(Dispatchers.Main) {
        withTimeoutOrNull(30_000L) {
            suspendCancellableCoroutine<String> { cont ->
                val main = Handler(Looper.getMainLooper())
                val wv = WebView(context.applicationContext)
                wv.settings.javaScriptEnabled = true
                wv.settings.domStorageEnabled = true
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, finishedUrl: String?) {
                        view.evaluateJavascript(
                            "(function(){return document.body ? document.body.innerText : ''})()"
                        ) { raw ->
                            val text = runCatching {
                                (Json.parseToJsonElement(raw ?: "null") as? JsonPrimitive)?.contentOrNull
                            }.getOrNull()?.trim() ?: ""
                            if ((text.startsWith("{") || text.startsWith("[") || text.startsWith(")]}'")) && cont.isActive) {
                                cont.resume(text)
                                main.post { view.destroy() }
                            }
                            // altrimenti è la pagina di verifica: aspetto il redirect
                        }
                    }
                }
                cont.invokeOnCancellation { main.post { wv.destroy() } }
                wv.loadUrl(url, headers + ("Accept" to "application/json"))
            }
        }
    }

    /** mod. 42: carica [url] in una WebView invisibile con i cookie dati e restituisce (testo, url finale) appena [ready] è vero, o null dopo [timeoutMs]. */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun pageText(url: String, cookieUrl: String, cookies: List<String>, ready: (String) -> Boolean, timeoutMs: Long = 25_000): Pair<String, String>? {
        if (!hasNetwork(context)) return null   // senza rete la pagina non arriva: inutile aspettare
        val host = runCatching { URL(url).host }.getOrNull() ?: return null
        return withContext(Dispatchers.Main) {
            val cm = CookieManager.getInstance()
            fun names(): Set<String> = (cm.getCookie(cookieUrl) ?: "").split(";")
                .map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }.toSet()
            val before = names()
            val written = cookies.map { it.trim() }.filter { '=' in it && it.substringBefore('=').isNotBlank() }
            written.forEach { c ->   // i cookie «__Host-» non accettano Domain
                cm.setCookie(cookieUrl, if (c.startsWith("__Host-")) "$c; Path=/; Secure" else "$c; Domain=.google.com; Path=/; Secure")
            }
            // Niente flush qui: i cookie servono solo in memoria per questo caricamento, mai su disco.
            val wv = WebView(context.applicationContext)
            try {
                wv.settings.javaScriptEnabled = true
                wv.settings.domStorageEnabled = true
                // Fuori da una finestra la WebView ha misura 0: con una misura da telefono la pagina si dispone
                // e innerText non arriva vuoto.
                wv.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
                wv.layout(0, 0, 1080, 1920)
                wv.webViewClient = WebViewClient()   // i link restano nella WebView invisibile, niente browser
                wv.loadUrl(url)
                val result = withTimeoutOrNull(timeoutMs) {
                    var found: Pair<String, String>? = null
                    while (found == null) {
                        delay(1_000)
                        val text = suspendCancellableCoroutine<String> { cont ->
                            wv.evaluateJavascript("(function(){return document.body ? document.body.innerText : ''})()") { raw ->
                                val t = runCatching {
                                    (Json.parseToJsonElement(raw ?: "null") as? JsonPrimitive)?.contentOrNull
                                }.getOrNull() ?: ""
                                if (cont.isActive) cont.resume(t)
                            }
                        }
                        val current = wv.url ?: url
                        val otherHost = runCatching { URL(current).host != host }.getOrDefault(false)
                        // pronta, oppure mandata altrove (di solito la pagina di accesso di Google)
                        if (ready(text) || otherHost) found = text to current
                    }
                    found
                }
                // Nel registro mai il testo: può contenere il nome dell'account.
                result?.let { DiagLog.http(context, url, 200, "(testo della pagina, ${it.first.length} caratteri)") }
                result
            } finally {
                wv.stopLoading()
                // Niente resti della pagina: cache, localStorage e IndexedDB dell'origine letta.
                wv.clearCache(true)
                WebStorage.getInstance().deleteOrigin("https://$host")
                wv.destroy()
                // Cancello i cookie scritti e quelli aggiunti durante il caricamento.
                val toRemove = written.map { it.substringBefore('=').trim() }.toSet() + (names() - before)
                toRemove.forEach { name ->
                    cm.setCookie(cookieUrl, "$name=; Max-Age=0; Domain=.google.com; Path=/; Secure")
                    cm.setCookie(cookieUrl, "$name=; Max-Age=0; Path=/; Secure")
                }
                cm.flush()
            }
        }
    }

    companion object {
        /** Controlla il codice HTTP come in windows/usageai/providers/base.py e restituisce il corpo. */
        fun require(r: Resp, authCodes: Set<Int> = setOf(401, 403)): String {
            when {
                r.status in authCodes -> throw AuthException("Accesso scaduto o non valido: rifai l'accesso o aggiorna la credenziale.")
                r.status == 429 -> throw ApiException("Troppe richieste (HTTP 429): riprovo al prossimo controllo.", 429, r.body)
                r.status >= 500 -> throw ApiException("Servizio non disponibile (HTTP ${r.status}).", r.status, r.body)
                r.status != 200 -> throw ApiException("Risposta inattesa (HTTP ${r.status}).", r.status, r.body)
            }
            return r.body
        }
    }
}
