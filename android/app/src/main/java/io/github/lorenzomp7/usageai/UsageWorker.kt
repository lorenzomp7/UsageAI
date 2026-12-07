package io.github.lorenzomp7.usageai

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.concurrent.TimeUnit

/** Un controllo completo di tutti i servizi configurati: scarica, valuta, notifica, aggiorna il widget. */
object UsageChecker {
    /** Un controllo alla volta (periodico, «Aggiorna ora», allarme del reset): niente stato perso né avvisi doppi. */
    private val mutex = Mutex()

    suspend fun check(context: Context) {
        mutex.withLock { checkLocked(context) }
        // mod. 8: stato dei servizi dopo la consegna degli avvisi e fuori dal Mutex: lento o annullato non tocca i consumi
        if (ServiceStatusCheck.run(context)) UsageWidget.updateAll(context)
    }

    /** Lavori che devono finire anche se la schermata si chiude (es. «Togli» un account). */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** «Aggiorna ora» della schermata: gira sull'I/O, nello scope dell'app; [done] torna sul thread principale (rev. 6). */
    fun checkFromUi(context: Context, done: () -> Unit) {
        val app = context.applicationContext
        appScope.launch {
            try { check(app) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                DiagLog.internal(app, surfaceErrorLine(Instant.now(), "Aggiorna ora", e.javaClass.simpleName))
            }
            withContext(Dispatchers.Main) { done() }
        }
    }

    /**
     * Account in più tolto (mod. 20 e 60): dentro il Mutex, così un controllo in corso non rimette niente, dimentica
     * stato, errore, righe, storico, avvisi in coda, silenzi, notifiche e «già avvisato» di Copilot di [id]. Un account aggiunto dopo con lo
     * stesso numero riparte da zero.
     */
    fun forgetAccount(context: Context, id: String) {
        if (!isAccountId(id)) return
        val app = context.applicationContext
        appScope.launch {
            mutex.withLock {
                Store(app).forgetAccount(id)
                Storico.togli(app) { isAccountKey(it, id) }
                AlertDelivery.cancelAccount(app, id)
                // Copilot oltre i crediti: un account aggiunto subito dopo con lo stesso numero, senza un controllo in
                // mezzo, ha il suo avviso (seconda revisione di B1, problema 1).
                SaldiPrefs.setCopilotNotified(app, SaldiPrefs.copilotNotified(app) - id)
            }
            UsageWidget.updateAll(app)
        }
    }

    private suspend fun checkLocked(context: Context) {
        val store = Store(context)
        // Credenziali cambiate prima di questo controllo (mod. 4); quelle cambiate durante restano per il prossimo.
        val changed = store.credentialChanged
        // Rev. 7 (M4, D46): credenziale di Copilot cambiata = account nuovo; esce dai già avvisati «oltre i crediti».
        copilotCredenzialiCambiate(changed).takeIf { it.isNotEmpty() }?.let { SaldiPrefs.setCopilotNotified(context, SaldiPrefs.copilotNotified(context) - it) }
        val http = Http(context)
        val now = Instant.now()
        val previous = store.lastWindows
        val errors = store.errors.toMutableMap()
        val warned = store.authWarned.toMutableSet()
        val fresh = mutableListOf<UsageWindow>()
        val kept = mutableListOf<UsageWindow>()
        val all = (SERVICES + Conti.servizi(context)).filter { store.isEnabled(it.id) }   // mod. 20
        // Revisione della rev. 7 (P1): testo cifrato **prima** delle letture; un token rinnovato si salva solo sopra di esso.
        val grezze = all.associate { it.id to store.credenzialeGrezza(it.id) }
        val plan = credentialPlan(all.map { it.id }, store::readCredential, store.credentialFailStreaks,
            store.credentialFailSince, now.toEpochMilli())   // rev. 6; revisione N4: serie e tempo dal primo errore
        store.credentialFailStreaks = plan.streaks
        store.credentialFailSince = plan.failSince
        val active = plan.readable.mapNotNull { (id, cred) -> all.firstOrNull { it.id == id }?.let { it to cred } }

        for ((service, letta) in active) {
            // Rev. 7 (M1, D41): un token di Codex o Grok rinnovato ma non salvato al controllo prima si usa e si prova
            // una volta a salvarlo; finché resta solo in memoria il servizio lo dice al posto di «Errore inatteso»;
            // se intanto l'accesso è cambiato: «Accesso cambiato» (mod. 67), per questo sta dentro il try.
            var grezza = grezze[service.id]
            try {
                val credential = usaTokenInSospeso(service.id, letta, TokenNonSalvati) { v -> store.updateCredentialSe(service.id, v, grezza)?.also { grezza = it } }
                val ws = withContext(CredenzialeLetta(service.id, grezza)) { service.fetch(http, store, credential) }
                fresh += ws.map { it.copy(fetchedAt = now) }   // mod. 7
                if (TokenNonSalvati.contiene(service.id)) errors[service.id] = tokenNonSalvatoText(service.name) else errors.remove(service.id)
                warned.remove(service.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthException) {
                errors[service.id] = e.message ?: "Accesso scaduto"
                kept += previous.filter { ownsWindow(service.id, it) }
                if (service.id !in warned) {
                    warned += service.id
                    if (store.authAlertsEnabled) Notifier.authExpired(context, service.name, e.message ?: "")
                }
            } catch (e: ApiException) {
                errors[service.id] = e.message ?: "Errore"
                kept += previous.filter { ownsWindow(service.id, it) }
            } catch (e: Exception) {
                errors[service.id] = "Errore inatteso: ${e.javaClass.simpleName}"
                kept += previous.filter { ownsWindow(service.id, it) }
            }
        }
        // Rev. 6 (A1): salvata ma non decifrabile (telefono nuovo, dati ripristinati): resta configurata, con l'errore
        // e una volta l'avviso di accesso, invece di sparire in silenzio dal controllo.
        val issues = credentialIssues(plan, warned, errors)
        errors.clear(); errors.putAll(issues.errors)
        warned.clear(); warned.addAll(issues.warned)
        for (id in plan.unreadable) kept += previous.filter { ownsWindow(id, it) }
        for ((id, _) in plan.failed) kept += previous.filter { ownsWindow(id, it) }   // errore passeggero: righe di prima
        if (store.authAlertsEnabled) for (id in issues.notify) {
            Notifier.authExpired(context, all.first { it.id == id }.name, issues.errors[id] ?: UNREADABLE_CREDENTIAL_TEXT)
        }

        val activeIds = active.map { it.first.id }.toSet() + plan.unreadable + plan.failed.map { it.first }
        val base = changed.fold(store.state) { s, p -> forgetLastUtil(s, p) }
        val (alerts, newState) = evaluate(fresh, store.settings, base, now)
        store.state = newState
        // rev. 6 (A4): da qui ogni passo è protetto da solo; un errore va nel registro e gli altri partono lo stesso
        val logErr: (String, Throwable) -> Unit = { n, e -> DiagLog.internal(context, surfaceErrorLine(Instant.now(), n, e.javaClass.simpleName)) }
        passoProtetto("Storico", logErr) { Storico.registra(context, fresh, now) }   // mod. 21: storico di 30 giorni
        store.credentialChanged = store.credentialChanged - changed
        // I servizi spenti spariscono da schermata e widget (la credenziale resta salvata).
        // mod. 3 e 54: schermata e widget leggono le finestre già con giorni di uso e ritmo recente
        store.lastWindows = enrichWindows((fresh + kept).filter { windowOwner(it) in activeIds }.sortedBy { w -> SERVICES.indexOfFirst { it.id == w.provider } },
            newState, store.settings.workDays, now)
        store.errors = errors.filterKeys { it in activeIds }
        store.authWarned = warned
        store.lastCheck = now.toEpochMilli()
        passoProtetto("Allarme del reset", logErr) { ResetAlarm.update(context, now) }   // mod. 57
        val saldi: List<Alert> = passoProtetto("Avvisi dei saldi", logErr) { SaldiAvvisi.check(context, store.lastWindows, now) } ?: emptyList()   // mod. 52
        val piu: List<Alert> = passoProtetto("Avvisi in più", logErr) { AvvisiPiu.check(context, store.lastWindows, store.state, now) } ?: emptyList()   // mod. 43, 44, 55, 58
        passoProtetto("Notifiche", logErr) { AlertDelivery.deliver(context, alerts + saldi + piu, store.lastWindows, now) }   // mod. 5, 26, 38
        passoProtetto("Widget", logErr) { UsageWidget.updateAll(context) }
        passoProtetto("Barra di stato e Tasker", logErr) { LiveSurfaces.afterCheck(context, store.lastWindows, now) }   // mod. 25, 28, 39
        passoProtetto("Orologio", logErr) { Orologio.afterCheck(context, store.lastWindows, now) }   // mod. 30
    }
}

class UsageWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        UsageChecker.check(applicationContext)
        return Result.success()
    }

    /** Serve sotto Android 12, dove un lavoro urgente (allarme del reset, mod. 57) gira in primo piano. */
    override suspend fun getForegroundInfo(): ForegroundInfo = ResetAlarm.foregroundInfo(applicationContext)

    companion object {
        private const val PERIODIC = "usage_periodic"
        private const val NOW = "usage_now"

        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Controllo ogni 15 minuti (il minimo concesso da Android per i lavori periodici). */
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<UsageWorker>(15, TimeUnit.MINUTES)
                .setConstraints(network)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        }

        /** Avvia o ferma il controllo automatico secondo l'impostazione salvata. */
        fun applySetting(context: Context) {
            if (Store(context).backgroundEnabled) schedule(context) else cancel(context)
        }

        fun runNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<UsageWorker>().setConstraints(network).build()
            // Un tocco sul widget non annulla il controllo in corso (rev. 6): quello aggiorna lo stesso widget.
            WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, req)
        }
    }
}
