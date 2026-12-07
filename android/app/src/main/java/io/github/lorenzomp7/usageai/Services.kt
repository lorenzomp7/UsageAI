package io.github.lorenzomp7.usageai

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant

/** Credenziale speciale: usa i cookie del login fatto nella WebView dell'app. */
const val WEBVIEW_LOGIN = "webview"

/**
 * Un servizio di cui leggere il consumo. Gli endpoint non sono documentati dai produttori:
 * sono quelli che usano le loro pagine web. Se cambiano, va aggiornato qui e in Parsers.kt.
 */
abstract class Service(
    val id: String,
    val loginUrl: String?,      // null: niente login nell'app (Google lo blocca, o serve un token)
    val cookieUrl: String?,     // sito dei cookie della WebView
    val loginCookies: List<String>,   // cookie (o prefisso) che indica che l'accesso è fatto
    val pasteLabel: String,
    val pasteHelp: String,
    val usagePage: String,
) {
    open val name: String get() = PROVIDER_NAMES[id] ?: id
    /** Accesso con codice dal browser, se il servizio lo offre. */
    open val deviceLogin: DeviceLogin? get() = null
    abstract suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow>

    protected suspend fun cookies(http: Http, credential: String, default: String): String {
        val url = cookieUrl
        return if (credential == WEBVIEW_LOGIN && url != null) http.webViewCookies(url) else cookieHeader(credential, default)
    }
}

// ---------------- Accesso con codice (device flow) ----------------

/** Codice da mostrare all'utente e dati per controllare se ha confermato. */
data class DeviceStart(
    val userCode: String,
    val url: String,
    val intervalSeconds: Long,
    val expiresAt: Instant,
    val state: Map<String, String>,
)

sealed class DevicePoll {
    object Pending : DevicePoll()
    object SlowDown : DevicePoll()
    data class Done(val credential: String) : DevicePoll()
}

/** L'utente apre una pagina, inserisce il codice e l'app riceve un token (salvato cifrato). */
interface DeviceLogin {
    val help: String
    val buttonLabel: String get() = "Codice"   // mod. 11
    suspend fun start(http: Http): DeviceStart
    suspend fun poll(http: Http, start: DeviceStart): DevicePoll
}

private fun form(vararg pairs: Pair<String, String>): String =
    pairs.joinToString("&") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }

/**
 * Codex: stessi passi di «codex login --device-auth» (codice di Codex CLI, login/src/device_code_auth.rs,
 * Apache-2.0). Usa l'identificativo client della CLI di Codex: OpenAI potrebbe cambiarlo o limitarlo,
 * per questo restano anche l'accesso nell'app e il cookie.
 */
object CodexDeviceLogin : DeviceLogin {
    private const val ISSUER = "https://auth.openai.com"
    const val CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"

    override val help = "Va abilitato una volta in ChatGPT → Impostazioni → Sicurezza → «Accesso con codice " +
        "dispositivo per Codex». Poi apri la pagina, accedi e inserisci il codice (vale 15 minuti)."

    override suspend fun start(http: Http): DeviceStart {
        val body = buildJsonObject { put("client_id", JsonPrimitive(CLIENT_ID)) }.toString()
        val r = http.post("$ISSUER/api/accounts/deviceauth/usercode", mapOf("Accept" to "application/json"),
            body, "application/json")
        if (r.status == 404) throw ApiException("L'accesso con codice non è attivo: abilitalo in ChatGPT → " +
            "Impostazioni → Sicurezza, poi riprova.", 404)
        val (id, code, interval) = Parsers.codexUserCode(Http.require(r))
        return DeviceStart(code, "$ISSUER/codex/device", interval, Instant.now().plus(Duration.ofMinutes(15)),
            mapOf("device_auth_id" to id))
    }

    override suspend fun poll(http: Http, start: DeviceStart): DevicePoll {
        val body = buildJsonObject {
            put("device_auth_id", JsonPrimitive(start.state.getValue("device_auth_id")))
            put("user_code", JsonPrimitive(start.userCode))
        }.toString()
        val r = http.post("$ISSUER/api/accounts/deviceauth/token", mapOf("Accept" to "application/json"),
            body, "application/json")
        if (r.status == 403 || r.status == 404) return DevicePoll.Pending
        val (code, verifier) = Parsers.codexDeviceToken(Http.require(r, emptySet()))
        val t = http.post("$ISSUER/oauth/token", mapOf("Accept" to "application/json"), form(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to "$ISSUER/deviceauth/callback",
            "client_id" to CLIENT_ID,
            "code_verifier" to verifier,
        ), "application/x-www-form-urlencoded")
        return DevicePoll.Done(Parsers.oauthTokens(Http.require(t, emptySet()), Instant.now()).toCredential())
    }

    /** Rinnovo del token, come fa la CLI (POST JSON a /oauth/token). */
    suspend fun refresh(http: Http, token: Parsers.OAuthToken): Parsers.OAuthToken {
        val rt = token.refresh ?: throw AuthException("Accesso a ChatGPT scaduto: rifai «Codice».")
        val body = buildJsonObject {
            put("client_id", JsonPrimitive(CLIENT_ID))
            put("grant_type", JsonPrimitive("refresh_token"))
            put("refresh_token", JsonPrimitive(rt))
        }.toString()
        val r = http.post("$ISSUER/oauth/token", mapOf("Accept" to "application/json"), body, "application/json")
        if (r.status == 400 || r.status == 401) throw AuthException("Accesso a ChatGPT scaduto: rifai «Codice».")
        return Parsers.oauthTokens(Http.require(r), Instant.now(), token)
    }
}

/**
 * Grok: stessi passi di «grok login --device-auth» (codice della CLI di Grok, auth/device_code.rs,
 * Apache-2.0): issuer auth.x.ai, flusso standard OAuth 2.0 per dispositivi (RFC 8628).
 */
object GrokDeviceLogin : DeviceLogin {
    private const val ISSUER = "https://auth.x.ai"
    const val CLIENT_ID = "b1a00492-073a-47ea-816f-4c329264a828"
    private const val SCOPES = "openid profile email offline_access grok-cli:access api:access"
    private val HEADERS = mapOf("Accept" to "application/json", "x-grok-client-surface" to "ui")

    override val help = "Apri la pagina, accedi con il tuo account xAI/Grok e conferma il codice."

    override suspend fun start(http: Http): DeviceStart {
        val r = http.post("$ISSUER/oauth2/device/code", HEADERS,
            form("client_id" to CLIENT_ID, "scope" to SCOPES, "referrer" to "grok-build"),
            "application/x-www-form-urlencoded")
        if (r.status == 404) throw ApiException("xAI non offre l'accesso con codice per questo account.", 404)
        val d = Parsers.grokDeviceCode(Http.require(r, emptySet()))
        val url = d.verificationUriComplete ?: (d.verificationUri + (if ('?' in d.verificationUri) "&" else "?") +
            "user_code=" + URLEncoder.encode(d.userCode, "UTF-8"))
        return DeviceStart(d.userCode, url, d.interval, Instant.now().plusSeconds(d.expiresIn),
            mapOf("device_code" to d.deviceCode))
    }

    override suspend fun poll(http: Http, start: DeviceStart): DevicePoll {
        val r = http.post("$ISSUER/oauth2/token", HEADERS, form(
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
            "device_code" to start.state.getValue("device_code"),
            "client_id" to CLIENT_ID,
        ), "application/x-www-form-urlencoded")
        if (r.status == 200) return DevicePoll.Done(Parsers.oauthTokens(r.body, Instant.now()).toCredential())
        return when (Parsers.oauthError(r.body)) {
            "authorization_pending" -> DevicePoll.Pending
            "slow_down" -> DevicePoll.SlowDown
            "access_denied" -> throw ApiException("Accesso negato su xAI.")
            "expired_token" -> throw ApiException("Il codice è scaduto: riprova.")
            else -> throw ApiException("Accesso a xAI non riuscito (HTTP ${r.status}).", r.status, r.body)
        }
    }

    suspend fun refresh(http: Http, token: Parsers.OAuthToken): Parsers.OAuthToken {
        val rt = token.refresh ?: throw AuthException("Accesso a Grok scaduto: rifai «Codice».")
        val r = http.post("$ISSUER/oauth2/token", HEADERS,
            form("grant_type" to "refresh_token", "refresh_token" to rt, "client_id" to CLIENT_ID),
            "application/x-www-form-urlencoded")
        if (r.status == 400 || r.status == 401) throw AuthException("Accesso a Grok scaduto: rifai «Codice».")
        return Parsers.oauthTokens(Http.require(r), Instant.now(), token)
    }
}

/**
 * Mod. 11: Copilot con il codice di GitHub (device flow di un'OAuth App, permesso read:user). Il token arriva come
 * stringa semplice e si salva cifrato come quello incollato. Senza [COPILOT_CLIENT_ID] il pulsante non compare.
 */
object CopilotDeviceLogin : DeviceLogin {
    private val HEADERS = mapOf("Accept" to "application/json")

    override val help = "Apri la pagina di GitHub, accedi e inserisci il codice. UsageAI riceve un token che legge " +
        "solo il tuo profilo (permesso read:user) e lo salva cifrato."
    override val buttonLabel = "Accedi con GitHub"

    override suspend fun start(http: Http): DeviceStart {
        val r = http.post("https://github.com/login/device/code", HEADERS,
            form("client_id" to COPILOT_CLIENT_ID, "scope" to "read:user"), "application/x-www-form-urlencoded")
        githubHttpError(r.status, r.body)?.let { throw ApiException(it, r.status) }
        val d = githubDeviceCode(r.body)
        return DeviceStart(d.userCode, d.verificationUri, d.interval, Instant.now().plusSeconds(d.expiresIn),
            mapOf("device_code" to d.deviceCode))
    }

    override suspend fun poll(http: Http, start: DeviceStart): DevicePoll {
        val r = http.post("https://github.com/login/oauth/access_token", HEADERS, form(
            "client_id" to COPILOT_CLIENT_ID,
            "device_code" to start.state.getValue("device_code"),
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
        ), "application/x-www-form-urlencoded")
        githubHttpError(r.status, r.body)?.let { throw ApiException(it, r.status) }
        return when (val p = githubPoll(r.body)) {
            GithubPoll.Pending -> DevicePoll.Pending
            GithubPoll.SlowDown -> DevicePoll.SlowDown
            is GithubPoll.Token -> DevicePoll.Done(p.token)
            is GithubPoll.Failed -> throw ApiException(p.message, r.status)
        }
    }
}

object ClaudeService : Service(
    id = "claude",
    loginUrl = "https://claude.ai/login",
    cookieUrl = "https://claude.ai",
    loginCookies = listOf("sessionKey"),
    pasteLabel = "sessionKey",
    pasteHelp = "Sul PC: claude.ai in Chrome → F12 → Application → Cookies → https://claude.ai → copia il valore di «sessionKey».",
    usagePage = "https://claude.ai/settings/usage",
) {
    private const val BASE = "https://claude.ai/api"

    /**
     * [account]: sessionKey di un account in più (D13). La richiesta porta i cookie della WebView con il suo
     * sessionKey al posto di quello del principale, senza scriverli nella WebView, e senza il ripiego nella WebView,
     * che manderebbe la sessione del principale: davanti alla verifica di Cloudflare si riprova al prossimo controllo.
     */
    private suspend fun getJson(http: Http, path: String, account: String? = null): String {
        val cookies = http.webViewCookies("https://claude.ai")
        val headers = mapOf(
            "Accept" to "application/json",
            "Referer" to "https://claude.ai/settings/usage",
            "Cookie" to if (account == null) cookies else claudeAccountCookie(cookies, account),
        )
        val r = http.fetch(BASE + path, headers, webViewFallback = account == null)
        if (account != null && r.body.trimStart().startsWith("<")) {
            // status 0 come la rete: usage() non riprova senza cedar_ember e non ricorda niente
            throw ApiException("Verifica di claude.ai in corso: riprovo al prossimo controllo.", 0)
        }
        if (r.status == 403) {
            val low = r.body.lowercase()
            if (r.body.trimStart().startsWith("{") && ("auth" in low || "session" in low))
                throw AuthException("Sessione di claude.ai scaduta: rifai l'accesso.")
            throw ApiException("Richiesta bloccata da claude.ai (HTTP 403): riprovo al prossimo controllo.", 403, r.body)
        }
        return Http.require(r, setOf(401))
    }

    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        // Il sessionKey (dal login o incollato) va messo tra i cookie della WebView,
        // così la richiesta porta anche gli altri cookie (es. quelli di Cloudflare).
        val key = credential.removePrefix("sessionKey=").trim()
        val host = "https://claude.ai"
        if (!http.webViewCookies(host).contains("sessionKey=$key")) {
            http.setWebViewCookie(host, "sessionKey=$key; Domain=.claude.ai; Path=/; Secure")
        }
        return read(http, store, null)
    }

    /** Account in più (Conti.kt): legge con il suo sessionKey senza toccare i cookie della WebView. */
    suspend fun fetchAccount(http: Http, store: Store, credential: String): List<UsageWindow> =
        read(http, store, credential.removePrefix("sessionKey=").trim())

    private suspend fun read(http: Http, store: Store, account: String?): List<UsageWindow> {
        store.cache(id, "org")?.let { org ->
            try {
                return usage(http, store, org, account)
            } catch (e: AuthException) {
                // organizzazione cambiata? la ricalcolo sotto
            } catch (e: ApiException) {
                // idem
            }
        }
        val org = Parsers.claudeOrgId(getJson(http, "/organizations", account))
            ?: throw ApiException("Nessuna organizzazione trovata per questo account")
        store.setCache(id, "org", org)
        return usage(http, store, org, account)
    }

    /** Con ?cedar_ember=1 arrivano anche i reset dei limiti; se Claude lo rifiuta, richiedo senza (e lo ricordo). */
    private suspend fun usage(http: Http, store: Store, org: String, account: String?): List<UsageWindow> {
        if (store.cache(id, "no_cedar_ember") == null) {
            try {
                return Parsers.claude(getJson(http, "/organizations/$org/usage?cedar_ember=1", account))
            } catch (e: ApiException) {
                if (e.status == 429 || e.status >= 500 || e.status == 0) throw e
                // Lo ricordo solo se senza il parametro funziona (un blocco di Cloudflare fallirebbe comunque).
                val windows = Parsers.claude(getJson(http, "/organizations/$org/usage", account))
                store.setCache(id, "no_cedar_ember", "1")
                return windows
            }
        }
        return Parsers.claude(getJson(http, "/organizations/$org/usage", account))
    }
}

object CodexService : Service(
    id = "codex",
    loginUrl = "https://chatgpt.com/auth/login",
    cookieUrl = "https://chatgpt.com",
    loginCookies = listOf("__Secure-next-auth.session-token"),
    pasteLabel = "Cookie di chatgpt.com",
    pasteHelp = "Più semplice: usa «Codice» (accesso dal browser con un codice). Oppure, se il login nell'app non va " +
        "(con Google non funziona): sul PC apri chatgpt.com in Chrome → F12 → " +
        "Network → ricarica → clicca una richiesta a chatgpt.com → Request Headers → copia tutto il valore di «cookie».",
    usagePage = "https://chatgpt.com/codex/settings/usage",
) {
    override val deviceLogin: DeviceLogin get() = CodexDeviceLogin

    private suspend fun fetchWithToken(http: Http, store: Store, saved: Parsers.OAuthToken, credential: String): List<UsageWindow> {
        var token = saved
        if (token.expiringSoon(Instant.now())) {
            // revisione della rev. 7 (P1): si salva solo sopra la credenziale da cui è nato il rinnovo
            val grezza = grezzaLetta(store.scopedId(id)) { store.credenzialeGrezza(id) }
            // rev. 6: rinnovo e salvataggio non annullabili (il refresh token ruota); rev. 7 (M1): se il salvataggio
            // fallisce ancora dopo i tentativi, il token si usa lo stesso e resta in memoria per il controllo dopo
            token = rinnovaSenzaAnnullare({ CodexDeviceLogin.refresh(http, saved) }, nonSalvato = { t, _ ->
                TokenNonSalvati.registra(store.scopedId(id), credential, t.toCredential()) }) { salvaRinnovato(store.scopedId(id), TokenNonSalvati) { store.updateCredentialSe(id, it.toCredential(), grezza) } }
        }
        val headers = mutableMapOf("Accept" to "application/json", "Authorization" to "Bearer ${token.access}")
        token.accountId?.let { headers["ChatGPT-Account-Id"] = it }
        val usage = http.get("https://chatgpt.com/backend-api/wham/usage", headers)
        if (usage.status == 401) throw AuthException("Accesso a ChatGPT scaduto: rifai «Codice».")
        val windows = Parsers.codex(Http.require(usage))
        if (windows.isEmpty()) throw ApiException("Nessun limite di Codex per questo account (serve un piano Plus o superiore).")
        return resetExpiry(http, headers, windows, false)   // mod. 46
    }

    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        Parsers.oauthCredential(credential)?.let { return fetchWithToken(http, store, it, credential) }
        val viaWebView = credential == WEBVIEW_LOGIN
        val cookie = cookies(http, credential, "__Secure-next-auth.session-token")
        val session = http.fetch("https://chatgpt.com/api/auth/session",
            mapOf("Accept" to "application/json", "Cookie" to cookie), viaWebView)
        val token = Parsers.codexAccessToken(Http.require(session))
            ?: throw AuthException("Sessione di chatgpt.com scaduta: rifai l'accesso.")
        val headers = mapOf("Accept" to "application/json", "Cookie" to cookie, "Authorization" to "Bearer $token")
        val usage = http.fetch("https://chatgpt.com/backend-api/wham/usage", headers, viaWebView)
        val windows = Parsers.codex(Http.require(usage))
        if (windows.isEmpty()) throw ApiException("Nessun limite di Codex per questo account (serve un piano Plus o superiore).")
        return resetExpiry(http, headers, windows, viaWebView)   // mod. 46
    }

    /**
     * Mod. 46: scadenza dei reset dei limiti, chiesta solo se c'è la riga «codex:resets» (una richiesta in più solo per
     * chi ha dei reset), con le stesse intestazioni di wham/usage. Un errore qui non toglie le finestre già lette.
     * UsageAI non riscatta mai un reset.
     */
    private suspend fun resetExpiry(http: Http, headers: Map<String, String>, windows: List<UsageWindow>,
                                    viaWebView: Boolean): List<UsageWindow> {
        if (windows.none { it.key == "codex:resets" }) return windows
        return try {
            val r = http.fetch("https://chatgpt.com/backend-api/wham/rate-limit-reset-credits", headers, viaWebView)
            if (r.status != 200) windows else withCodexResetExpiry(windows, codexResetFirstExpiry(r.body, Instant.now()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            windows
        }
    }
}

object GeminiService : Service(
    id = "gemini",
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = "Cookie di gemini.google.com",
    pasteHelp = "Google non permette l'accesso dentro le app. Sul PC apri gemini.google.com/usage in Chrome → F12 → " +
        "Network → ricarica → clicca la richiesta «usage» → Request Headers → copia tutto il valore di «cookie». " +
        "Google rinnova spesso questi cookie: se l'app segnala l'accesso scaduto, ricopiali.",
    usagePage = "https://gemini.google.com/usage",
) {
    private const val SIGNATURE = "2/dWbCvkVB0X16r9NPnxifeOAAqdCqMf0xeWvau9yPy7g="
    private const val VARIABLES = "{\"g1Request\":{\"entrypoints\":[\"GEMINI_USAGE_SETTINGS_UPGRADE_BANNER\"]}," +
        "\"workspaceRequest\":{\"recommendationsForSurfaceRequests\":[]}}"

    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        val url = "https://gemini.google.com/_/BardChatUi/graphql/schemas/GEMINI_WEB_GRAPHQL/executeQuery" +
            "?query_signature=${enc(SIGNATURE)}&variables=${enc(VARIABLES)}"
        val r = http.get(url, mapOf(
            "Accept" to "application/json",
            "Referer" to "https://gemini.google.com/usage",
            "Cookie" to cookieHeader(credential, "__Secure-1PSID"),
        ))
        return try {
            Parsers.gemini(Http.require(r))
        } catch (e: ApiException) {
            // mod. 42: query interna non valida (formato non riconosciuto o firma rifiutata con un 4xx): riserva
            // dalla pagina dei consumi. Non per 429, 5xx, rete o account senza limiti. Dopo un tentativo dalla
            // pagina fallito, il prossimo non prima di un'ora. Se la pagina non serve resta l'errore della query.
            if (!geminiPageFallbackWanted(e.status, e.formatChanged)) throw e
            if (!geminiPageAttemptDue(store.geminiPageFailedAt, System.currentTimeMillis())) throw e
            val page = try {
                GeminiPageReader.read(http, credential, Instant.now())
            } catch (c: CancellationException) {
                throw c
            } catch (a: AuthException) {
                store.geminiPageFailedAt = System.currentTimeMillis()
                throw a
            } catch (p: Exception) {
                null   // testo della pagina non riconosciuto: vale l'errore della query, non questo
            }
            if (page == null) {
                store.geminiPageFailedAt = System.currentTimeMillis()
                throw e
            }
            store.geminiPageFailedAt = 0L
            page
        }
    }
}

object CursorService : Service(
    id = "cursor",
    loginUrl = "https://cursor.com/dashboard",
    cookieUrl = "https://cursor.com",
    loginCookies = listOf("WorkosCursorSessionToken"),
    pasteLabel = "WorkosCursorSessionToken",
    pasteHelp = "Sul PC: cursor.com/dashboard in Chrome → F12 → Application → Cookies → https://cursor.com → " +
        "copia il valore di «WorkosCursorSessionToken».",
    usagePage = "https://cursor.com/dashboard",
) {
    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val r = http.fetch("https://cursor.com/api/usage-summary", mapOf(
            "Accept" to "application/json",
            "Referer" to "https://cursor.com/dashboard",
            "Cookie" to cookies(http, credential, "WorkosCursorSessionToken"),
        ), credential == WEBVIEW_LOGIN)
        return Parsers.cursor(Http.require(r))
    }
}

object CopilotService : Service(
    id = "copilot",
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = "Token GitHub",
    // mod. 11: con l'accesso con codice disponibile l'aiuto lo propone per primo
    pasteHelp = if (COPILOT_CLIENT_ID.isBlank()) "Sul PC installa GitHub CLI, esegui «gh auth login» e poi «gh auth token», " +
        "e incolla qui il token che stampa." else "Più semplice: «Accedi con GitHub». In alternativa, sul PC installa " +
        "GitHub CLI, esegui «gh auth login» e poi «gh auth token», e incolla qui il token.",
    usagePage = "https://github.com/settings/copilot",
) {
    override val deviceLogin: DeviceLogin? get() = if (COPILOT_CLIENT_ID.isBlank()) null else CopilotDeviceLogin   // mod. 11

    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val r = http.get("https://api.github.com/copilot_internal/user", mapOf(
            "Authorization" to "token ${credential.trim()}",
            "Accept" to "application/json",
            "X-Github-Api-Version" to "2025-04-01",
        ))
        if (r.status == 404) throw ApiException("Questo account GitHub non ha Copilot, o il token non è accettato.", 404)
        return Parsers.copilot(Http.require(r))
    }
}

private val PERPLEXITY_COOKIES = listOf(
    "__Secure-authjs.session-token", "authjs.session-token",
    "__Secure-next-auth.session-token", "next-auth.session-token",
)

object PerplexityService : Service(
    id = "perplexity",
    loginUrl = "https://www.perplexity.ai/",
    cookieUrl = "https://www.perplexity.ai",
    loginCookies = PERPLEXITY_COOKIES,
    pasteLabel = "Cookie o session-token di perplexity.ai",
    pasteHelp = "Sul PC: www.perplexity.ai in Chrome → F12 → Application → Cookies → https://www.perplexity.ai → " +
        "copia il valore di «__Secure-authjs.session-token» (o «__Secure-next-auth.session-token»).",
    usagePage = "https://www.perplexity.ai/account/usage",
) {
    private const val URL = "https://www.perplexity.ai/rest/billing/credits?version=2.18&source=default"
    private const val QUOTA_URL = "https://www.perplexity.ai/rest/billing/quota"

    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val viaWebView = credential == WEBVIEW_LOGIN
        val raw = credential.trim().removePrefix("Cookie:").removePrefix("cookie:").trim()
        val candidates = when {
            viaWebView -> listOf(http.webViewCookies(cookieUrl!!))
            '=' in raw -> listOf(raw)
            else -> {
                val known = store.cache(id, "cookie_name")
                (listOfNotNull(known) + PERPLEXITY_COOKIES.filter { it != known }).map { "$it=$raw" }
            }
        }
        for (cookie in candidates) {
            val r = http.fetch(URL, mapOf(
                "Accept" to "application/json",
                "Cookie" to cookie,
                "Origin" to "https://www.perplexity.ai",
                "Referer" to "https://www.perplexity.ai/account/usage",
            ), viaWebView)
            if (r.status == 401 || r.status == 403) continue
            val body = Http.require(r)
            if (!viaWebView && '=' !in raw) store.setCache(id, "cookie_name", cookie.substringBefore('='))
            val windows = Parsers.perplexity(body)
            // Ricerche del mese: indirizzo dell'app di Perplexity, formato non documentato (lettura prudente).
            if (store.cache(id, "no_quota") == null) {
                val q = runCatching { http.fetch(QUOTA_URL, mapOf(
                    "Accept" to "application/json", "Cookie" to cookie,
                    "Origin" to "https://www.perplexity.ai", "Referer" to "https://www.perplexity.ai/account/usage",
                ), viaWebView) }.getOrNull()
                if (q?.status == 404 || q?.status == 405) store.setCache(id, "no_quota", "1")
                if (q != null && q.status == 200) return Parsers.perplexityQuota(q.body) + windows
            }
            return windows
        }
        throw AuthException("Sessione di Perplexity scaduta: rifai l'accesso o copia di nuovo il cookie.")
    }
}

object GrokService : Service(
    id = "grok",
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = "Token della CLI di Grok",
    pasteHelp = "Più semplice: usa «Codice» e accedi dal telefono. In alternativa, sul PC esegui «grok login» con la " +
        "CLI ufficiale di Grok, apri il file .grok/auth.json nella tua cartella utente e copia il valore di «key».",
    usagePage = "https://grok.com",
) {
    override val deviceLogin: DeviceLogin get() = GrokDeviceLogin

    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        var oauth = Parsers.oauthCredential(credential)
        if (oauth != null && oauth.expiringSoon(Instant.now())) {
            val vecchio = oauth
            val grezza = grezzaLetta(store.scopedId(id)) { store.credenzialeGrezza(id) }   // revisione della rev. 7 (P1)
            // rev. 6: rinnovo e salvataggio non annullabili (il refresh token ruota); rev. 7 (M1): come Codex
            oauth = rinnovaSenzaAnnullare({ GrokDeviceLogin.refresh(http, vecchio) }, nonSalvato = { t, _ ->
                TokenNonSalvati.registra(store.scopedId(id), credential, t.toCredential()) }) { salvaRinnovato(store.scopedId(id), TokenNonSalvati) { store.updateCredentialSe(id, it.toCredential(), grezza) } }
        }
        val headers = mutableMapOf(
            "Authorization" to "Bearer ${oauth?.access ?: credential.trim()}",
            "x-xai-token-auth" to "xai-grok-cli",
            "Accept" to "application/json",
        )
        oauth?.userId?.let { headers["x-userid"] = it }
        val r = http.get("https://cli-chat-proxy.grok.com/v1/billing?format=credits", headers)
        if (r.status == 401 || r.status == 403) throw AuthException(
            if (oauth != null) "Accesso a Grok scaduto: rifai «Codice»."
            else "Il token di Grok è scaduto: esegui «grok login» e ricopialo, oppure usa «Codice».")
        // mod. 53: uso per prodotto, saldo acquistato, percentuale da grok.com se manca, reset dei limiti
        val body: String = Http.require(r)
        val token: String = oauth?.access ?: credential.trim()
        val now: Instant = Instant.now()
        val extra: GrokProxyExtra = grokProxyExtra(body)
        val web: Double? = if (extra.percentMissing && extra.hasPeriod) webPercent(http, token, now) else null
        val credits: List<UsageWindow> =
            if (extra.percentMissing && web == null && extra.prepaid != null) emptyList()   // solo saldo: va bene
            else Parsers.grok(body, web)                                                     // senza niente: errore di sempre
        return credits + listOfNotNull(extra.products, extra.prepaid, remainingResets(http, token, now))
    }

    /**
     * Ripiego (D6): percentuale da GetGrokCreditsConfig di grok.com, con lo stesso token della CLI e 6 s di tempo.
     * Best-effort: un errore qualsiasi dà null (mai «accesso scaduto»: lo decide solo la risposta della CLI).
     */
    private suspend fun webPercent(http: Http, token: String, now: Instant): Double? = try {
        val r = http.postGrpcWeb(GROK_CREDITS_CONFIG_URL, grokWebHeaders(token), GROK_CREDITS_CONFIG_BODY, 6_000)
        if (r.status != 200 || (r.grpcStatus != null && r.grpcStatus.trim() != "0")) null
        else grokCreditsConfigPercent(r.body, now)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * Reset dei limiti disponibili (D3) da GetRemainingResets di grok.com, in sola lettura (RedeemReset non si chiama
     * mai), 5 s di tempo. Best-effort: un errore toglie solo questa riga.
     */
    private suspend fun remainingResets(http: Http, token: String, now: Instant): UsageWindow? = try {
        val r = http.postGrpcWeb(GROK_RESETS_URL, grokWebHeaders(token), GROK_RESETS_BODY, 5_000)
        if (r.status != 200 || (r.grpcStatus != null && r.grpcStatus.trim() != "0")) null
        else grokResetsWindow(grokResetExpiries(r.body, now))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}

object MistralService : Service(
    id = "mistral",
    loginUrl = "https://admin.mistral.ai/subscription",
    cookieUrl = "https://admin.mistral.ai",
    loginCookies = listOf("ory_session_"),
    pasteLabel = "Cookie di admin.mistral.ai",
    pasteHelp = "Sul PC: admin.mistral.ai/subscription in Chrome → F12 → Network → ricarica → clicca la richiesta " +
        "«subscription» → Request Headers → copia tutto il valore di «cookie» (deve contenere «ory_session_…»).",
    usagePage = "https://admin.mistral.ai/subscription",
) {
    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        // Pagina HTML: niente ripetizione nella WebView (servirebbe solo per risposte JSON).
        val r = http.get("https://admin.mistral.ai/subscription", mapOf(
            "Accept" to "text/html",
            "Cookie" to cookies(http, credential, "ory_session"),
        ))
        if (r.status == 401 || r.status == 403) throw AuthException("Sessione di Mistral scaduta: rifai l'accesso.")
        return Parsers.mistralHtml(Http.require(r))
    }
}

object OpenRouterService : Service(
    id = "openrouter",
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = "Chiave API di OpenRouter",
    pasteHelp = "Crea una chiave su openrouter.ai/settings/keys (inizia con sk-or-) e incollala qui. Se le dai un " +
        "limite di spesa l'app ti avvisa quando ti avvicini; il credito prepagato compare se OpenRouter lo concede.",
    usagePage = "https://openrouter.ai/activity",
) {
    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val headers = mapOf("Authorization" to "Bearer ${credential.trim()}", "Accept" to "application/json")
        val key = http.get("https://openrouter.ai/api/v1/key", headers)
        val out = Parsers.openRouterKey(Http.require(key, setOf(401))).toMutableList()
        runCatching { http.get("https://openrouter.ai/api/v1/credits", headers) }.getOrNull()
            ?.takeIf { it.status == 200 }?.let { out += Parsers.openRouterCredits(it.body) }
        if (out.isEmpty()) throw ApiException("La chiave non ha un limite di spesa e il credito non è leggibile: " +
            "imposta un limite alla chiave su openrouter.ai.")
        return out
    }
}

object KimiService : Service(
    id = "kimi",
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = "Chiave API di Kimi Code",
    pasteHelp = "Crea una chiave API nella console di Kimi Code (kimi.com/code → API keys) e incollala qui. " +
        "Serve l'abbonamento Kimi Code: le chiavi della piattaforma API di Moonshot non hanno questi limiti.",
    usagePage = "https://www.kimi.com/code",
) {
    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val r = http.get("https://api.kimi.com/coding/v1/usages", mapOf(
            "Authorization" to "Bearer ${credential.trim()}",
            "Accept" to "application/json",
        ))
        if (r.status == 401 || r.status == 403) throw AuthException("La chiave di Kimi Code non è valida o è scaduta.")
        if (r.status == 404) throw ApiException("Kimi non espone i consumi per questa chiave (serve Kimi Code).", 404)
        return Parsers.kimi(Http.require(r))
    }
}

// ---------------- Saldi prepagati delle API (mod. 47): logica in SaldiApiLogic.kt ----------------

object MoonshotService : Service(
    id = "moonshot",
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = "Chiave API di Moonshot (piattaforma API)",
    pasteHelp = "Crea una chiave API su platform.moonshot.ai (Console → API keys) e incollala. Per la piattaforma " +
        "cinese scrivi «cn:» prima della chiave. È diversa dalla chiave di Kimi Code.",
    usagePage = "https://platform.moonshot.ai/console",
) {
    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val (url, key) = moonshotTarget(credential)
        val r = http.get(url, mapOf("Authorization" to "Bearer $key", "Accept" to "application/json"))
        if (r.status == 401 || r.status == 403) throw AuthException("La chiave di $name non è valida.")
        return listOf(moonshotBalance(Http.require(r), if (url.contains("api.moonshot.cn")) "CNY" else "USD"))
    }
}

object XaiService : Service(
    id = "xai",
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = "Team ID e chiave di gestione di xAI",
    pasteHelp = "Su console.x.ai → Settings → Management Keys crea una chiave di gestione con la lettura della " +
        "fatturazione. Incolla il team ID, uno spazio e la chiave. Le chiavi delle API normali non funzionano.",
    usagePage = "https://console.x.ai",
) {
    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val (team, key) = xaiParts(credential)
            ?: throw ApiException("xAI: scrivi il team ID, uno spazio e la chiave di gestione.")
        val teamPath = URLEncoder.encode(team, "UTF-8").replace("+", "%20")
        val r = http.get("https://management-api.x.ai/v1/billing/teams/$teamPath/prepaid/balance",
            mapOf("Authorization" to "Bearer $key", "Accept" to "application/json"))
        if (r.status == 401 || r.status == 403) throw AuthException("La chiave di $name non è valida.")
        if (r.status == 404) throw ApiException("xAI non trova questo team: controlla il team ID.", 404, r.body)
        return listOf(xaiBalance(Http.require(r)))
    }
}

object DeepInfraService : Service(
    id = "deepinfra",
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = "Chiave API di DeepInfra",
    pasteHelp = "Crea una chiave API su deepinfra.com/dash e incollala.",
    usagePage = "https://deepinfra.com/dash/billing",
) {
    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val r = http.get("https://api.deepinfra.com/payment/checklist?compute_owed=true",
            mapOf("Authorization" to "Bearer ${credential.trim()}", "Accept" to "application/json"))
        if (r.status == 401 || r.status == 403) throw AuthException("La chiave di $name non è valida.")
        return listOf(deepInfraBalance(Http.require(r)))
    }
}

object FalService : Service(
    id = "fal",
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = "Chiave API di fal",
    pasteHelp = "Su fal.ai/dashboard/keys crea una chiave con il permesso di lettura della fatturazione (preset " +
        "BILLING o READONLY) e incollala.",
    usagePage = "https://fal.ai/dashboard/billing",
) {
    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val r = http.get("https://api.fal.ai/v1/account/billing?expand=credits",
            mapOf("Authorization" to "Key ${credential.trim()}", "Accept" to "application/json"))
        if (r.status == 401) throw AuthException("La chiave di $name non è valida.")
        if (r.status == 403) throw ApiException("fal: alla chiave manca il permesso di lettura della fatturazione.", 403, r.body)
        return listOf(falBalance(Http.require(r)))
    }
}

/** Mod. 47: dichiarata prima di SERVICES (le val di primo livello si inizializzano in ordine nello stesso file). */
val SALDI_API_SERVICES: List<Service> = listOf(MoonshotService, XaiService, DeepInfraService, FalService)

object ZaiService : Service(
    id = "zai",
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = "Chiave API di z.ai",
    pasteHelp = "Crea una chiave API su z.ai (GLM Coding Plan) e incollala qui. Se il tuo account è sulla piattaforma " +
        "cinese (open.bigmodel.cn), scrivi «cn:» prima della chiave, per esempio cn:abc123….",
    usagePage = "https://z.ai",
) {
    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val (url, key) = Parsers.zaiTarget(credential)
        val r = http.get(url, mapOf("Authorization" to "Bearer $key", "Accept" to "application/json"))
        if (r.status == 401 || r.status == 403) throw AuthException("La chiave di z.ai non è valida o è scaduta.")
        return Parsers.zai(Http.require(r))
    }
}

object DeepSeekService : Service(
    id = "deepseek",
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = "Chiave API di DeepSeek",
    pasteHelp = "Crea una chiave su platform.deepseek.com → API keys (inizia con «sk-») e incollala qui. " +
        "UsageAI legge solo il saldo prepagato.",
    usagePage = "https://platform.deepseek.com",
) {
    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val r = http.get("https://api.deepseek.com/user/balance", mapOf(
            "Authorization" to "Bearer ${credential.trim()}",
            "Accept" to "application/json",
        ))
        if (r.status == 401 || r.status == 403) throw AuthException("La chiave di DeepSeek non è valida.")
        return Parsers.deepseek(Http.require(r))
    }
}

/**
 * Mod. 16: OpenCode (anche OpenCode Go). Una credenziale sola, riconosciuta dalla forma (D4): chiave API di
 * OpenCode Go (senza «=») → zen/go/v1/usage; cookie (con «=») o «Accedi» → console (orgs, go/status e
 * billing/status con l'intestazione x-org-id; senza quella la console risponde 400). Indirizzi non documentati,
 * gli stessi di CodexBar (OpenCodeGo/OpenCodeGoUsageFetcher.swift, MIT). Lettura in ServiziCodingLogic.kt.
 */
object OpenCodeService : Service(
    id = "opencode",
    loginUrl = "https://opencode.ai/auth",
    cookieUrl = "https://opencode.ai",
    loginCookies = listOf("__Host-console_session=", "auth=", "__Host-auth="),   // con «=»: LoginActivity confronta per prefisso
    pasteLabel = "Chiave API di OpenCode Go o cookie di opencode.ai",
    pasteHelp = "Più semplice: crea una chiave API di OpenCode Go su opencode.ai (console → API keys) e incollala. " +
        "In alternativa usa «Accedi» oppure, dal PC, apri opencode.ai/console in Chrome → F12 → Network → ricarica → " +
        "una richiesta a opencode.ai → Request Headers → copia tutto il valore di «cookie».",
    usagePage = "https://opencode.ai/console",
) {
    private const val API = "https://opencode.ai/zen/go/v1/usage"
    private const val CONSOLE = "https://opencode.ai/console/api"
    private const val NO_GO = "Nessun abbonamento OpenCode Go su questo account."   // come openCodeConsole
    private const val EXPIRED = "Accesso a opencode.ai scaduto: rifai «Accedi» o incolla di nuovo il cookie."

    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        if (credential != WEBVIEW_LOGIN && !openCodeIsCookie(credential)) {
            val key = codingBearerToken(credential, "La chiave di OpenCode Go")
            val r = http.get(API, mapOf("Authorization" to "Bearer $key", "Accept" to "application/json"))
            if (r.status == 401 || r.status == 403) throw AuthException("La chiave di OpenCode Go non è valida.")
            return openCodeUsage(Http.require(r), Instant.now())
        }
        val headers = mapOf("Accept" to "application/json", "Cookie" to cookies(http, credential, "__Host-console_session"))
        suspend fun console(path: String, org: String?): Http.Resp {
            val r = http.get(CONSOLE + path, if (org == null) headers else headers + ("x-org-id" to org))
            if (r.status == 401) throw AuthException(EXPIRED)
            return r
        }
        suspend fun readOrg(): String {
            val r = console("/orgs", null)
            if (r.status == 403) throw AuthException(EXPIRED)
            val org = openCodeOrgId(Http.require(r)) ?: throw ApiException("Nessun workspace trovato su opencode.ai.")
            store.setCache(id, "org", org)
            return org
        }
        // L'id del workspace resta in cache; se la console lo rifiuta lo dimentico e lo rileggo una volta.
        val saved: String? = store.cache(id, "org")
        var org: String = saved ?: readOrg()
        var status = console("/go/status", org)
        if (saved != null && status.status in setOf(400, 403, 404)) {
            store.setCache(id, "org", null)
            org = readOrg()
            status = console("/go/status", org)
        }
        if (status.status == 403) throw AuthException(EXPIRED)
        val body = Http.require(status)
        val windows: List<UsageWindow>? = try {
            openCodeConsole(body, Instant.now())
        } catch (e: ApiException) {
            if (e.formatChanged || e.message != NO_GO) throw e
            null   // niente Go: resta il saldo Zen, se c'è
        }
        // Saldo Zen facoltativo: un errore qui non toglie le finestre di Go.
        val zen: UsageWindow? = try {
            console("/billing/status", org).takeIf { it.status == 200 }?.let { openCodeZenBalance(it.body) }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            null
        }
        if (windows == null) return listOf(zen ?: throw ApiException(NO_GO))
        return windows + listOfNotNull(zen)
    }
}

/**
 * Mod. 17: Amp. Token di accesso di Amp (D5): POST ampcode.com/api/internal?userDisplayBalanceInfo, che risponde
 * con lo stesso testo di «amp usage» (Amp Free, piano, crediti personali e dei workspace). Indirizzo non
 * documentato, lo stesso di CodexBar (Amp/AmpUsageFetcher.swift, MIT). Lettura in ServiziCodingLogic.kt.
 */
object AmpService : Service(
    id = "amp",
    loginUrl = null,
    cookieUrl = null,
    loginCookies = emptyList(),
    pasteLabel = "Token di accesso di Amp",
    pasteHelp = "Crea un access token su ampcode.com → Settings e incollalo qui.",
    usagePage = "https://ampcode.com/settings",
) {
    private const val URL = "https://ampcode.com/api/internal?userDisplayBalanceInfo"
    private const val BODY = """{"method":"userDisplayBalanceInfo","params":{}}"""

    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val token = codingBearerToken(credential, "Il token di Amp")
        val r = http.post(URL, mapOf("Authorization" to "Bearer $token", "Accept" to "application/json"),
            BODY, "application/json")
        if (r.status == 401 || r.status == 403) throw AuthException("Accesso ad Amp scaduto: esegui «amp login» o crea un token nuovo.")
        return ampWindows(ampDisplayText(Http.require(r)), Instant.now())
    }
}

/**
 * Mod. 18: Windsurf. GetPlanStatus (protobuf su Connect) con la sessione del sito (4 valori del localStorage),
 * come CodexBar (Windsurf/WindsurfWebFetcher.swift, MIT). Indirizzo non documentato. «Accedi» legge i 4 valori
 * nella WebView (LoginActivity); la lettura della risposta sta in ServiziCodingLogic.kt.
 */
object WindsurfService : Service(
    id = "windsurf",
    loginUrl = "https://windsurf.com/profile",
    cookieUrl = "https://windsurf.com",
    loginCookies = emptyList(),
    pasteLabel = "Sessione di Windsurf (JSON)",
    pasteHelp = "Sul PC apri windsurf.com/profile in Chrome → F12 → Console → incolla il comando del README (legge " +
        "4 valori del localStorage e li copia negli appunti) → incolla qui la riga copiata. Oppure usa «Accedi».",
    usagePage = "https://windsurf.com/subscription/usage",
) {
    private const val URL = "https://windsurf.com/_backend/exa.seat_management_pb.SeatManagementService/GetPlanStatus"

    override suspend fun fetch(http: Http, store: Store, credential: String): List<UsageWindow> {
        val auth = windsurfAuth(credential)
            ?: throw AuthException("Sessione di Windsurf non valida: incolla il JSON con i 4 valori.")
        val (status, body) = http.postBytes(URL, mapOf(
            "Connect-Protocol-Version" to "1",
            "Origin" to "https://windsurf.com",
            "Referer" to "https://windsurf.com/profile",
            "x-auth-token" to auth.session,
            "x-devin-session-token" to auth.session,
            "x-devin-auth1-token" to auth.auth1,
            "x-devin-account-id" to auth.account,
            "x-devin-primary-org-id" to auth.org,
        ), windsurfRequest(auth.session), "application/proto")
        if (status == 401 || status == 403) throw AuthException("Accesso a Windsurf scaduto: copia di nuovo la sessione.")
        Http.require(Http.Resp(status, ""))   // 429, 5xx e altri codici come gli altri servizi (corpo binario: non si tiene)
        return windsurfWindows(body, Instant.now())
    }
}

val SERVICES: List<Service> = listOf(
    ClaudeService, CodexService, GeminiService, CursorService, CopilotService, OpenCodeService, AmpService, WindsurfService,
    PerplexityService, GrokService, MistralService, OpenRouterService, KimiService, ZaiService, DeepSeekService,
) + SALDI_API_SERVICES   // mod. 47
