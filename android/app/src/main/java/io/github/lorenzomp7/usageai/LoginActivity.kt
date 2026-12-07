package io.github.lorenzomp7.usageai

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Accesso a un servizio dentro una WebView. Appena compare il cookie di sessione salva la
 * credenziale (cifrata) e torna alla schermata principale.
 *
 * Extra: EXTRA_SERVICE (id del servizio), EXTRA_URL (es. link di accesso ricevuto via email).
 */
class LoginActivity : Activity() {
    /** Rev. 7 (M2, D43): salvataggi e letture delle credenziali fuori dal thread principale; annullato in onDestroy. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var web: WebView
    private lateinit var service: Service
    private var done = false
    private var initialCookie: String? = null   // cookie già presente prima del login (forse scaduto)
    private var windsurfPending = false   // mod. 18: lettura del localStorage in corso (una alla volta)
    private var windsurfSame = 0   // rev. 6: tentativi con la sessione già salvata sulla stessa pagina (avviso al terzo)
    private var windsurfUltimaPagina: String? = null   // pagina dell'ultimo tentativo: se cambia, il contatore riparte
    private var windsurfTotale = 0   // tentativi con la sessione già salvata su qualunque pagina (avviso comunque al sesto)
    private var windsurfAvvisato = false   // il Toast della sessione già salvata esce una volta sola
    private var windsurfSalvataggiFalliti = 0   // rev. 7 (M3): salvataggi falliti, per i nuovi tentativi da soli
    private val windsurfRetry = Runnable { if (!done && !isFinishing && ::web.isInitialized) readWindsurfBundle(web) }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        service = SERVICES.firstOrNull { it.id == intent.getStringExtra(EXTRA_SERVICE) } ?: run { finish(); return }
        val loginUrl = service.loginUrl ?: run { finish(); return }
        title = "Accedi a ${service.name}"
        web = WebView(this)
        setContentView(web)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(web, true)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                // Windsurf non usa un cookie di sessione: i 4 valori stanno nel localStorage (mod. 18).
                if (service.id == WindsurfService.id) readWindsurfBundle(view) else checkForSession(url ?: "")
            }
        }

        val host = service.cookieUrl ?: loginUrl
        initialCookie = sessionCookie()
        val start = intent.getStringExtra(EXTRA_URL)?.takeIf { it.startsWith("$host/") } ?: loginUrl
        web.loadUrl(start)
        Toast.makeText(
            this,
            "Accedi con email e password (o GitHub/Microsoft se il sito li offre). L'accesso con Google " +
                "non funziona dentro le app: in quel caso usa «Incolla».",
            Toast.LENGTH_LONG,
        ).show()
    }

    private fun sessionCookie(): String? {
        val host = service.cookieUrl ?: return null
        val cookies = CookieManager.getInstance().getCookie(host) ?: return null
        // Il nome può essere un prefisso (es. «ory_session_» di Mistral) o diviso in pezzi «.0», «.1».
        return cookies.split(";").map { it.trim() }.firstOrNull { c ->
            service.loginCookies.any { name -> c.startsWith(name) && '=' in c }
        }
    }

    private fun checkForSession(url: String) {
        if (done) return
        val match = sessionCookie() ?: return
        // Un cookie già presente all'apertura vale solo se il sito non mostra più la pagina di accesso.
        val onLoginPage = listOf("/login", "/auth", "signin", "sign-in").any { it in url.lowercase() }
        if (match == initialCookie && onLoginPage) return
        done = true
        CookieManager.getInstance().flush()
        // Per Claude salvo il sessionKey (funziona anche se i cookie della WebView vengono cancellati);
        // per gli altri uso direttamente i cookie della WebView, che il sito rinnova da solo.
        val credential = if (service.id == ClaudeService.id) match.substringAfter("=") else WEBVIEW_LOGIN
        // Rev. 7 (M2, D43): la cifratura va sull'I/O e finisce anche se la schermata si chiude; il resto solo se c'è.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!salvaCredenzialeSuIo({ Store(this@LoginActivity).setCredential(service.id, credential) }) { credenzialeNonSalvata() }) {
                done = false   // revisione N5: l'app resta aperta; si riprova al prossimo caricamento della pagina
                return@launch
            }
            Toast.makeText(this@LoginActivity, "Accesso a ${service.name} fatto", Toast.LENGTH_SHORT).show()
            setResult(RESULT_OK)
            finish()
        }
    }

    /**
     * Mod. 18: legge dal localStorage della pagina (windsurf.com o app.devin.ai, l'origine in cui si è fatto
     * l'accesso) i 4 valori della sessione di Windsurf. Se ci sono tutti li salva come credenziale (JSON compatto,
     * cifrato come gli altri), esattamente come checkForSession. La pagina è un'app che può scriverli dopo il
     * caricamento: finché mancano riprovo ogni 3 secondi. Da provare su un account vero (D6). Le chiavi si leggono
     * solo se la pagina è https su windsurf.com (o un sottodominio) o app.devin.ai ([windsurfLoginHostOk]): non da
     * un'altra origine aperta nella WebView. Valori con caratteri di controllo → come se mancassero.
     */
    private fun readWindsurfBundle(view: WebView) {
        if (done || windsurfPending) return
        if (!windsurfLoginHostOk(view.url)) return   // altra origine: riprovo al prossimo onPageFinished
        val js = "(function(){try{var ks=['devin_session_token','devin_auth1_token','devin_account_id'," +
            "'devin_primary_org_id'];var o={};for(var i=0;i<ks.length;i++){var v=localStorage.getItem(ks[i]);" +
            "if(v===null||v==='')return '';try{var p=JSON.parse(v);if(typeof p==='string'||typeof p==='number')" +
            "v=String(p);}catch(e){}o[ks[i]]=v;}return JSON.stringify(o);}catch(e){return '';}})()"
        windsurfPending = true
        view.evaluateJavascript(js) { raw ->
            if (done || isFinishing) { windsurfPending = false; return@evaluateJavascript }
            val text: String = runCatching {
                (Json.parseToJsonElement(raw ?: "null") as? JsonPrimitive)?.contentOrNull
            }.getOrNull() ?: ""
            // La pagina può essere cambiata mentre lo script girava: il risultato vale solo se è ancora fidata.
            val auth = if (windsurfLoginHostOk(view.url)) runCatching { windsurfAuth(text) }.getOrNull() else null
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                // Rev. 7 (M2, D43): la credenziale salvata si decifra sull'I/O; la lettura resta «una alla volta» fino
                // alla fine della decifratura.
                val salvata = try {
                    if (auth == null) null else withContext(Dispatchers.IO) { Store(applicationContext).credential(service.id) }
                } finally {
                    windsurfPending = false
                }
                if (done || isFinishing) return@launch
                // Rev. 6: la sessione già salvata (scaduta) non si risalva; riprovo finché l'accesso non la cambia.
                val nuovo = auth != null && windsurfBundleIsNew(salvata, auth)
                if (auth == null || !nuovo) {
                    val passo = windsurfSameSessionStep(windsurfSame, windsurfTotale, windsurfUltimaPagina, view.url,
                        auth != null, windsurfAvvisato)
                    windsurfSame = passo.count
                    windsurfTotale = passo.total
                    windsurfUltimaPagina = view.url
                    if (passo.warn) {
                        windsurfAvvisato = true
                        Toast.makeText(this@LoginActivity, "È la sessione già salvata: se è scaduta esci da Windsurf e rientra",
                            Toast.LENGTH_LONG).show()
                    }
                    view.removeCallbacks(windsurfRetry)   // un solo nuovo tentativo in attesa, anche dopo più pagine
                    view.postDelayed(windsurfRetry, 3_000)
                    return@launch
                }
                done = true
                val compact = kotlinx.serialization.json.buildJsonObject {
                    put("devin_session_token", JsonPrimitive(auth.session))
                    put("devin_auth1_token", JsonPrimitive(auth.auth1))
                    put("devin_account_id", JsonPrimitive(auth.account))
                    put("devin_primary_org_id", JsonPrimitive(auth.org))
                }.toString()
                if (!salvaCredenzialeSuIo({ Store(this@LoginActivity).setCredential(service.id, compact) }) { credenzialeNonSalvata() }) {
                    done = false   // revisione N5: l'app resta aperta; rev. 7 (M3): nuovo tentativo fra 3 s
                    // al massimo WINDSURF_SAVE_RETRY_MAX volte; poi, come prima, al prossimo caricamento della pagina
                    if (windsurfNuovoTentativoDopoErrore(++windsurfSalvataggiFalliti)) {
                        web.removeCallbacks(windsurfRetry)
                        web.postDelayed(windsurfRetry, 3_000)
                    }
                    return@launch
                }
                Toast.makeText(this@LoginActivity, "Accesso a ${service.name} fatto", Toast.LENGTH_SHORT).show()
                setResult(RESULT_OK)
                finish()
            }
        }
    }

    /** Revisione N5: la cifratura è fallita anche dopo i tentativi; la schermata resta aperta. */
    private fun credenzialeNonSalvata() {
        Toast.makeText(this, CREDENTIAL_SAVE_FAILED_TEXT, Toast.LENGTH_LONG).show()
    }

    @Deprecated("Gestione del tasto Indietro dentro la WebView")
    override fun onBackPressed() {
        if (::web.isInitialized && web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        scope.cancel()   // rev. 7 (M2): un salvataggio già partito finisce lo stesso (NonCancellable sull'I/O)
        if (::web.isInitialized) {
            web.removeCallbacks(windsurfRetry)
            web.destroy()
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SERVICE = "service"
        const val EXTRA_URL = "url"
    }
}
