package io.github.lorenzomp7.usageai

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var store: Store
    private lateinit var servicesBox: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var refreshButton: Button
    private lateinit var tShortField: EditText
    private lateinit var tLongField: EditText
    private lateinit var paceBox: CheckBox
    private lateinit var forecastBox: CheckBox
    private lateinit var workDaysSpinner: android.widget.Spinner   // mod. 3
    private lateinit var marginField: EditText
    private lateinit var dailyBox: CheckBox
    private lateinit var resetBox: CheckBox
    private lateinit var exactAlarmButton: Button
    private lateinit var unusedBox: CheckBox                 // mod. 5
    private lateinit var unusedLongHoursField: EditText
    private lateinit var unusedLongPctField: EditText
    private lateinit var unusedShortMinField: EditText
    private lateinit var unusedShortPctField: EditText
    private lateinit var quietBox: CheckBox                  // mod. 38
    private lateinit var quietStartField: EditText
    private lateinit var quietEndField: EditText
    private lateinit var expiryBox: CheckBox                 // mod. 52
    private lateinit var balanceLowField: EditText           // mod. 14
    private lateinit var prossimiBox: LinearLayout           // mod. 49
    private lateinit var reserveSpinner: android.widget.Spinner   // mod. 43
    private lateinit var roomyBox: CheckBox                  // mod. 58
    private lateinit var mondayBox: CheckBox                 // mod. 44
    private lateinit var notifBox: CheckBox
    private lateinit var shortBox: CheckBox
    private lateinit var longBox: CheckBox
    private lateinit var authBox: CheckBox
    private lateinit var statusBox: CheckBox        // mod. 8
    private lateinit var statusAlertBox: CheckBox
    private lateinit var backgroundBox: CheckBox
    private lateinit var updateText: TextView   // mod. 35
    /** Mod. 61: mini-grafici della schermata in costruzione, riempiti dopo il ciclo da loadSparks. */
    private val sparkTargets = mutableListOf<Pair<android.widget.ImageView, UsageWindow>>()
    private var sparkJob: kotlinx.coroutines.Job? = null
    private var protezioneBox: CheckBox? = null   // mod. 29

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        Notifier.createChannels(this)
        UsageWorker.applySetting(this)
        if (Build.VERSION.SDK_INT >= 33 && !Notifier.canNotify(this)) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContentView(buildUi())
        loadSettingsIntoFields()
        // Mod. 35: controllo aggiornamenti all'apertura (e ogni 24 h in background). Una versione nuova mai
        // mostrata apre la finestra una volta; dalla notifica la apre sempre. Con la rotazione solo lo stato.
        Updater.schedule(this)
        if (savedInstanceState == null) {
            val fromNotification = intent?.getBooleanExtra(Updater.EXTRA_UPDATE, false) == true
            intent?.removeExtra(Updater.EXTRA_UPDATE)
            checkUpdate(silent = !fromNotification, offer = fromNotification)
        } else {
            checkUpdate(silent = true, offer = false, offerUnseen = false)
        }
    }

    override fun onResume() {
        super.onResume()
        render()
        updateExactAlarmUi()
        ResetAlarm.update(this)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** Mod. 29: lo sblocco delle credenziali vale solo finché l'app resta in primo piano. */
    override fun onStop() {
        CredenzialiProtette.unlockedUntil = 0L
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(Updater.EXTRA_UPDATE, false)) {   // mod. 35
            intent.removeExtra(Updater.EXTRA_UPDATE)
            checkUpdate(silent = false, offer = true)
        }
    }

    @Deprecated("Risultato del login")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_LOGIN && resultCode == RESULT_OK) refresh()
    }

    // ---------- mattoncini dell'interfaccia ----------

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(s: String, sizeSp: Float = 15f, bold: Boolean = false, dim: Float = 1f) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        alpha = dim
    }

    private fun section(title: String) = text(title, 18f, bold = true).apply { setPadding(0, dp(24), 0, dp(4)) }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun smallButton(label: String, onClick: () -> Unit) = button(label, onClick).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }

    private fun field(hint: String) = EditText(this).apply {
        this.hint = hint
        inputType = InputType.TYPE_CLASS_TEXT
        setSingleLine()
    }

    private fun buildUi(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }
        col.addView(text("UsageAI", 26f, bold = true))
        col.addView(text("Consumo dei tuoi abbonamenti AI, controllato ogni 15 minuti", 14f, dim = 0.7f))

        statusText = text("", 13f, dim = 0.7f).apply { setPadding(0, dp(8), 0, 0) }
        col.addView(statusText)
        refreshButton = button("Aggiorna ora") { refresh() }
        col.addView(refreshButton)

        servicesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(servicesBox)
        prossimiBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }.also { col.addView(it) }   // mod. 49

        col.addView(section("Avvisi"))
        col.addView(text("Valgono per tutti i servizi. Ogni avviso ha il suo interruttore.", 12f, dim = 0.6f))
        fun check(label: String) = CheckBox(this).apply { text = label }.also { col.addView(it) }
        fun indent(v: View) = v.apply { setPadding(dp(32), paddingTop, paddingRight, paddingBottom) }
        notifBox = check("Notifiche attive (interruttore generale)")
        backgroundBox = check("Controllo automatico ogni 15 minuti")
        shortBox = check("Soglie delle sessioni brevi (es. 5 ore)")
        tShortField = field("es. 80").also { col.addView(indent(it)) }
        longBox = check("Soglie dei periodi lunghi (settimana o mese)")
        tLongField = field("es. 50, 75, 90").also { col.addView(indent(it)) }
        col.addView(indent(text("Più soglie separate da virgola.", 12f, dim = 0.6f)))
        paceBox = check("Avviso sul ritmo: periodo lungo consumato più veloce del tempo passato")
        col.addView(indent(text("…oltre quanti punti di anticipo (vale anche per la Previsione)", 14f)))
        marginField = field("10").also { col.addView(indent(it)) }
        forecastBox = check("Previsione: avviso quando al ritmo attuale finisci prima del reset (periodi lunghi)")
        // mod. 3: giorni di uso a settimana
        col.addView(text("Giorni di uso a settimana", 14f).apply { setPadding(0, dp(8), 0, 0) })
        workDaysSpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                WORK_DAY_OPTIONS.map { it.second })
        }.also { col.addView(it) }
        col.addView(text("Ritmo, previsione e quota giornaliera dei periodi lunghi contano solo questi giorni.", 12f, dim = 0.6f))
        dailyBox = check("Quota giornaliera: 100% / giorni (di uso) del periodo (settimana = 14,29% al giorno, lun-ven = 20%)")
        authBox = check("Avviso quando l'accesso a un servizio scade")
        statusBox = check("Stato dei servizi: pallino giallo o rosso quando un servizio ha problemi in corso")   // mod. 8
        statusAlertBox = check("Notifica quando inizia un disservizio grave").also { indent(it) }
        resetBox = check("Avviso di reset: una finestra quasi esaurita è di nuovo disponibile")
        exactAlarmButton = button("Consenti l'avviso all'ora esatta (Sveglie e promemoria)") {
            if (Build.VERSION.SDK_INT >= 31) {
                val intent = Intent(
                    android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:$packageName"),
                )
                try {
                    startActivity(intent)
                } catch (e: Exception) {
                    Toast.makeText(this, "Apri Impostazioni > App > UsageAI > Sveglie e promemoria", Toast.LENGTH_LONG).show()
                }
            }
        }.also { col.addView(indent(it)) }
        resetBox.setOnCheckedChangeListener { _, _ -> updateExactAlarmUi() }
        // Quota non usata prima del reset (mod. 5)
        unusedBox = check("Quota non usata: avviso quando una finestra sta per azzerarsi con molta quota libera")
        col.addView(indent(text("Settimana o mese: ore prima del reset", 14f)))
        unusedLongHoursField = field("12").apply { inputType = InputType.TYPE_CLASS_NUMBER }.also { col.addView(indent(it)) }
        col.addView(indent(text("Settimana o mese: avvisa se resta più del (%)", 14f)))
        unusedLongPctField = field("40").apply { inputType = InputType.TYPE_CLASS_NUMBER }.also { col.addView(indent(it)) }
        col.addView(indent(text("Sessione: minuti prima del reset", 14f)))
        unusedShortMinField = field("60").apply { inputType = InputType.TYPE_CLASS_NUMBER }.also { col.addView(indent(it)) }
        col.addView(indent(text("Sessione: avvisa se resta più del (%)", 14f)))
        unusedShortPctField = field("50").apply { inputType = InputType.TYPE_CLASS_NUMBER }.also { col.addView(indent(it)) }
        // Ore di silenzio (mod. 38)
        quietBox = check("Ore di silenzio: di notte niente notifiche (tranne accesso scaduto ed esaurimento entro 1 ora)")
        col.addView(indent(text("Dalle ore (0-23)", 14f)))
        quietStartField = field("23").apply { inputType = InputType.TYPE_CLASS_NUMBER }.also { col.addView(indent(it)) }
        col.addView(indent(text("Alle ore (0-23)", 14f)))
        quietEndField = field("7").apply { inputType = InputType.TYPE_CLASS_NUMBER }.also { col.addView(indent(it)) }
        col.addView(indent(text("Gli avvisi della notte arrivano tutti insieme alla fine.", 12f, dim = 0.6f)))
        expiryBox = check("Crediti in scadenza: avviso 3 giorni prima (Perplexity, reset di Codex e Grok)")   // mod. 52, 46 e 53
        col.addView(indent(text("Saldo prepagato basso sotto (nella valuta del saldo)", 14f)))
        balanceLowField = field("5").apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL }.also { col.addView(indent(it)) }
        // mod. 43: riserva dei periodi lunghi, una per tutti i servizi
        col.addView(text("Riserva settimanale (periodi lunghi)", 14f).apply { setPadding(0, dp(8), 0, 0) })
        reserveSpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                RESERVE_OPTIONS.map { if (it == 0) "Nessuna" else "$it%" })
        }.also { col.addView(it) }
        col.addView(text("Avviso quando mancano 5 punti alla riserva e quando ci entri; la barra mostra la parte tenuta da parte.",
            12f, dim = 0.6f))
        roomyBox = check("Molto spazio nella sessione: avviso senza suono a metà sessione se sei sotto il 15%")   // mod. 58
        mondayBox = check("Riepilogo del lunedì (dalle 8, senza suono)")   // mod. 44
        col.addView(button("Salva impostazioni") { saveSettings() })

        col.addView(text(
            "Le credenziali restano cifrate su questo telefono e vanno solo al sito del servizio. " +
                "Gli indirizzi usati per leggere il consumo non sono documentati dai produttori e potrebbero cambiare.",
            12f, dim = 0.6f,
        ).apply { setPadding(0, dp(16), 0, 0) })
        col.addView(button("Barra di stato, notifica fissa, Tasker e orologio…") { startActivity(Intent(this, BarraStatoActivity::class.java)) })   // mod. 25, 28, 30, 39
        protezioneBox = CheckBox(this).apply {   // mod. 29: subito, senza «Salva»
            text = "Proteggi le credenziali con impronta o PIN del telefono"
            isChecked = CredenzialiProtette.on(this@MainActivity)
            setOnCheckedChangeListener { box, on -> cambiaProtezione(box as CheckBox, on) }
        }.also { col.addView(it) }

        col.addView(section("Aggiornamenti"))   // mod. 35
        updateText = text("", 13f, dim = 0.7f)
        col.addView(updateText)
        col.addView(button("Controlla aggiornamenti") { checkUpdate(silent = false) })
        showUpdateStatus(null)

        col.addView(section("Diagnosi"))   // mod. 41
        col.addView(text("Registro delle ultime 200 richieste, senza password né cookie: utile per segnalare un problema.",
            12f, dim = 0.6f))
        val diagButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        diagButtons.addView(smallButton("Copia log") { copyDiagLog() })
        diagButtons.addView(smallButton("Cancella") { clearDiagLog() })
        col.addView(diagButtons)
        return ScrollView(this).apply { addView(col) }
    }

    private fun render() {
        val now = Instant.now()
        val state = store.state
        // mod. 3 e 54: un'impostazione appena cambiata vale subito
        val windows = enrichWindows(store.lastWindows, state, store.settings.workDays, now)
        val errors = store.errors
        servicesBox.removeAllViews()
        showUpcomingResets(windows, now)   // mod. 49

        for (s in SERVICES) {
            val configured: Boolean = store.hasCredential(s.id)   // rev. 6: niente decifrature sul thread principale
            val enabled = store.isEnabled(s.id)
            servicesBox.addView(section(s.name).also { ServiceStatusUi.decorate(this, it, s.id) })   // mod. 8
            ServiceStatusUi.row(this, s.id)?.let { servicesBox.addView(it) }
            servicesBox.addView(CheckBox(this).apply {
                text = "Controlla ${s.name}"
                isChecked = enabled
                setOnCheckedChangeListener { _, on ->
                    store.setEnabled(s.id, on)
                    if (on) refresh() else {
                        store.lastWindows = store.lastWindows.filter { it.provider != s.id }
                        store.errors = store.errors - s.id
                        UsageWidget.updateAll(this@MainActivity)
                        render()
                    }
                }
            })
            val mine = if (enabled) windows.filter { it.provider == s.id } else emptyList()
            if (!configured) {
                servicesBox.addView(text("Non configurato.", 14f, dim = 0.7f))
            } else if (!enabled) {
                servicesBox.addView(text("Spento: non viene controllato (la credenziale resta salvata).", 14f, dim = 0.7f))
            } else if (mine.isEmpty() && s.id !in errors) {
                servicesBox.addView(text("In attesa del primo controllo.", 14f, dim = 0.7f))
            }
            for (w in mine) {
                if (w.isInfo) {
                    servicesBox.addView(text("${w.label}: ${w.note}", 14f, dim = 0.8f).apply {
                        setPadding(0, dp(8), 0, 0)
                        if (isLowBalance(w, SaldiPrefs.lowThreshold(this@MainActivity))) setTextColor(0xFFE68C14.toInt())   // mod. 14: saldo basso in arancione
                    })
                    continue
                }
                val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
                val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
                head.addView(text(w.label, 15f).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                head.addView(text("${w.utilization.roundToInt()}%", 20f, bold = true))
                head.addView(android.widget.ImageView(this).apply {   // mod. 61: nascosto finché non ci sono 3 punti
                    layoutParams = LinearLayout.LayoutParams(dp(56), dp(18)).apply { leftMargin = dp(8); bottomMargin = dp(4) }
                    visibility = View.GONE
                    sparkTargets += Pair(this, w)
                })
                row.addView(head)
                // mod. 40: barra con il segno tratteggiato del ritmo costante
                row.addView(PaceBarView(this).apply {
                    set(w.utilization, paceMarker(w, now))
                    setPadding(0, dp(4), 0, dp(4))
                    reservePct = if (w.isLong) AvvisiPiuPrefs.reserve(this@MainActivity) else 0   // mod. 43
                })
                row.addView(text(formatReset(w.resetsAt, now), 13f, dim = 0.7f))
                forecastText(w, now)?.let { row.addView(text(it, 13f, dim = 0.7f)) }
                if (w.isLong) AvvisiPiuPrefs.forecastRange(this, w.key)?.let { row.addView(text(forecastRangeText(it), 13f, dim = 0.7f)) }   // mod. 55
                // mod. 2: riserva o deficit e budget, sempre per i periodi lunghi
                if (w.isLong) paceLine(w, now)?.let { row.addView(text("Ritmo: $it", 13f, dim = 0.7f)) }
                todayText(w, state[w.key])?.let { row.addView(text("Oggi: ${it.removePrefix("oggi ")}", 13f, dim = 0.7f)) }
                reserveLine(w, AvvisiPiuPrefs.reserve(this))?.let { row.addView(text(it, 13f, dim = 0.7f)) }   // mod. 43
                // mod. 7: servizio in errore da più di 2 controlli, da quando il dato è fermo
                if (windowHasError(w, errors.keys)) staleDataText(w.fetchedAt, now, 2 * CHECK_INTERVAL_MS)?.let { row.addView(text(it, 13f, dim = 0.5f)) }
                servicesBox.addView(row)
            }
            if (enabled) errors[s.id]?.let { servicesBox.addView(text("⚠ $it", 13f).apply { setPadding(0, dp(6), 0, 0) }) }

            val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, 0) }
            if (s.loginUrl != null) buttons.addView(smallButton("Accedi") { protetto { openLogin(s, null) } })   // mod. 29
            s.deviceLogin?.let { login -> buttons.addView(smallButton(login.buttonLabel) { protetto { deviceLogin(s, login) } }) }   // mod. 11, 29
            buttons.addView(smallButton("Incolla") { protetto { askCredential(s) } })
            if (configured) buttons.addView(smallButton("Cancella") { protetto { remove(s) } })
            servicesBox.addView(buttons)
            val links = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            links.addView(smallButton("Pagina consumo") { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.usagePage))) })
            if (s.id == ClaudeService.id) links.addView(smallButton("Link email") { protetto { askLoginLink(s) } })   // mod. 29: è un accesso
            links.addView(smallButton("Storico") { startActivity(Intent(this, StoricoActivity::class.java).putExtra(StoricoActivity.EXTRA_PROVIDER, s.id)) })   // mod. 21
            servicesBox.addView(links)
            accountRows(s, configured, errors)   // mod. 20 e 60
        }
        loadSparks(now)   // mod. 61

        val last = if (store.lastCheck > 0) {
            val t = Instant.ofEpochMilli(store.lastCheck).atZone(ZoneId.systemDefault())
            "Ultimo controllo: %02d/%02d %02d:%02d".format(t.dayOfMonth, t.monthValue, t.hour, t.minute)
        } else "Nessun controllo ancora"
        val notif = if (Notifier.canNotify(this)) "" else "\nNotifiche disattivate: abilitale nelle impostazioni di Android."
        statusText.text = last + notif
    }

    private fun refresh() {
        refreshButton.isEnabled = false
        refreshButton.text = "Controllo in corso…"
        // rev. 6: sull'I/O e nello scope dell'app, così il controllo finisce anche se la schermata si chiude;
        // la lambda tiene solo un riferimento debole, così una schermata chiusa non resta in memoria fino alla fine.
        val ref = java.lang.ref.WeakReference(this)
        UsageChecker.checkFromUi(applicationContext) { ref.get()?.afterRefresh() }
    }

    /** Fine di «Aggiorna ora» sul thread principale (rev. 6). */
    private fun afterRefresh() {
        if (isFinishing || isDestroyed) return
        refreshButton.isEnabled = true
        refreshButton.text = "Aggiorna ora"
        render()
    }

    private fun loadSettingsIntoFields() {
        val s = store.settings
        notifBox.isChecked = store.notificationsEnabled
        backgroundBox.isChecked = store.backgroundEnabled
        authBox.isChecked = store.authAlertsEnabled
        statusBox.isChecked = StatusPrefs.enabled(this)   // mod. 8
        statusAlertBox.isChecked = StatusPrefs.alertEnabled(this)
        shortBox.isChecked = s.shortEnabled
        longBox.isChecked = s.longEnabled
        tShortField.setText(s.thresholdsShort.joinToString(", "))
        tLongField.setText(s.thresholdsLong.joinToString(", "))
        paceBox.isChecked = s.paceEnabled
        forecastBox.isChecked = s.forecastEnabled
        workDaysSpinner.setSelection(WORK_DAY_OPTIONS.indexOfFirst { it.first == s.workDays }.coerceAtLeast(0))
        marginField.setText(s.paceMargin.toString())
        dailyBox.isChecked = s.dailyEnabled
        resetBox.isChecked = s.resetEnabled
        unusedBox.isChecked = s.unusedEnabled
        unusedLongHoursField.setText(s.unusedLongHours.toString())
        unusedLongPctField.setText(s.unusedLongPct.toString())
        unusedShortMinField.setText(s.unusedShortMinutes.toString())
        unusedShortPctField.setText(s.unusedShortPct.toString())
        store.quietHours.let { q ->
            quietBox.isChecked = q.enabled
            quietStartField.setText(q.startHour.toString())
            quietEndField.setText(q.endHour.toString())
        }
        expiryBox.isChecked = SaldiPrefs.expiryAlertOn(this)   // mod. 52
        balanceLowField.setText(SaldiPrefs.lowThresholdText(this))   // mod. 14
        reserveSpinner.setSelection(RESERVE_OPTIONS.indexOf(AvvisiPiuPrefs.reserve(this)).coerceAtLeast(0))   // mod. 43
        roomyBox.isChecked = AvvisiPiuPrefs.roomyOn(this)   // mod. 58
        mondayBox.isChecked = AvvisiPiuPrefs.mondayOn(this)   // mod. 44
    }

    private fun saveSettings() {
        val oldWorkDays: Int = store.settings.workDays   // mod. 3
        try {
            // Quota non usata (mod. 5) e ore di silenzio (mod. 38)
            fun intIn(f: EditText, range: IntRange, error: String): Int {
                val v: Int = f.text.toString().trim().toIntOrNull() ?: throw IllegalArgumentException(error)
                if (v !in range) throw IllegalArgumentException(error)
                return v
            }
            val unusedLongH: Int = intIn(unusedLongHoursField, 1..48, "Ore prima del reset: da 1 a 48")
            val unusedLongP: Int = intIn(unusedLongPctField, 1..99, "Percentuale libera: da 1 a 99")
            val unusedShortM: Int = intIn(unusedShortMinField, 5..240, "Minuti prima del reset: da 5 a 240")
            val unusedShortP: Int = intIn(unusedShortPctField, 1..99, "Percentuale libera: da 1 a 99")
            val quietError = "Ore di silenzio: ore da 0 a 23, inizio diverso dalla fine"
            val quietStart: Int = intIn(quietStartField, 0..23, quietError)
            val quietEnd: Int = intIn(quietEndField, 0..23, quietError)
            require(quietStart != quietEnd) { quietError }
            val balanceLow: Double = balanceLowField.text.toString().trim().replace(',', '.').toDoubleOrNull()
                ?.takeIf { it.isFinite() && it in 0.0..10000.0 } ?: throw IllegalArgumentException("Saldo basso: un numero da 0 a 10000")   // mod. 14
            val margin = marginField.text.toString().trim().toIntOrNull()
                ?: throw IllegalArgumentException("Il margine deve essere un numero intero")
            require(margin in 1..50) { "Il margine sul ritmo va da 1 a 50 punti" }
            // copy: i campi che questa schermata non mostra restano come sono (es. resetEnabled).
            store.settings = store.settings.copy(
                shortEnabled = shortBox.isChecked,
                longEnabled = longBox.isChecked,
                thresholdsShort = parseThresholds(tShortField.text.toString()),
                thresholdsLong = parseThresholds(tLongField.text.toString()),
                paceEnabled = paceBox.isChecked,
                forecastEnabled = forecastBox.isChecked,
                workDays = WORK_DAY_OPTIONS[workDaysSpinner.selectedItemPosition.coerceIn(0, WORK_DAY_OPTIONS.size - 1)].first,
                paceMargin = margin,
                dailyEnabled = dailyBox.isChecked,
                resetEnabled = resetBox.isChecked,
                unusedEnabled = unusedBox.isChecked,
                unusedLongHours = unusedLongH,
                unusedLongPct = unusedLongP,
                unusedShortMinutes = unusedShortM,
                unusedShortPct = unusedShortP,
            )
            store.notificationsEnabled = notifBox.isChecked
            store.authAlertsEnabled = authBox.isChecked
            StatusPrefs.setEnabled(this, statusBox.isChecked)   // mod. 8
            StatusPrefs.setAlertEnabled(this, statusAlertBox.isChecked)
            store.backgroundEnabled = backgroundBox.isChecked
            store.quietHours = QuietHours(quietBox.isChecked, quietStart, quietEnd)
            SaldiPrefs.setLowThreshold(this, balanceLow)   // mod. 14
            SaldiPrefs.setExpiryAlertOn(this, expiryBox.isChecked)   // mod. 52
            AvvisiPiuPrefs.setReserve(this, RESERVE_OPTIONS[reserveSpinner.selectedItemPosition.coerceIn(0, RESERVE_OPTIONS.size - 1)])   // mod. 43
            AvvisiPiuPrefs.setRoomyOn(this, roomyBox.isChecked)   // mod. 58
            AvvisiPiuPrefs.setMondayOn(this, mondayBox.isChecked)   // mod. 44
            UsageWorker.applySetting(this)
            ResetAlarm.update(this)
            // mod. 25 e 39: notifiche spente → notifica fissa e icone spariscono subito (riaccese: tornano subito)
            io.github.lorenzomp7.usageai.LiveSurfaces.afterCheck(this, store.lastWindows, java.time.Instant.now())
            Toast.makeText(this, "Impostazioni salvate", Toast.LENGTH_SHORT).show()
            loadSettingsIntoFields()
            // mod. 3: la schermata applica subito i giorni di uso; per il widget li riscrive un controllo nuovo
            // (non questa schermata, per non scrivere lastWindows insieme al worker).
            if (store.settings.workDays != oldWorkDays) { render(); refresh() }
        } catch (e: IllegalArgumentException) {
            Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
        }
    }

    /** Il pulsante «all'ora esatta» serve solo da Android 12, senza permesso e con l'avviso di reset acceso. */
    private fun updateExactAlarmUi() {
        val show = Build.VERSION.SDK_INT >= 31 && !ResetAlarm.canExact(this) && resetBox.isChecked
        exactAlarmButton.visibility = if (show) View.VISIBLE else View.GONE
    }

    // ---------- account ----------

    private fun openLogin(s: Service, url: String?) {
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(this, LoginActivity::class.java)
                .putExtra(LoginActivity.EXTRA_SERVICE, s.id)
                .putExtra(LoginActivity.EXTRA_URL, url),
            REQ_LOGIN,
        )
    }

    private fun askLoginLink(s: Service) {
        val input = EditText(this).apply { hint = "https://claude.ai/…"; setSingleLine() }
        AlertDialog.Builder(this)
            .setTitle("Link di accesso")
            .setMessage("Su claude.ai/login scegli l'email, poi copia qui il link che ti arriva (tieni premuto sul pulsante nell'email → Copia link).")
            .setView(input)
            .setPositiveButton("Apri") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("https://claude.ai/")) openLogin(s, url)
                else Toast.makeText(this, "Il link deve iniziare con https://claude.ai/", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    /** Accesso con codice: mostra il codice, apre la pagina e aspetta la conferma. */
    private fun deviceLogin(s: Service, login: DeviceLogin) {
        val http = Http(applicationContext)
        scope.launch {
            val start = try { login.start(http) } catch (e: Exception) {
                Toast.makeText(this@MainActivity, e.message ?: "Accesso con codice non riuscito", Toast.LENGTH_LONG).show()
                return@launch
            }
            val dialog = AlertDialog.Builder(this@MainActivity)
                .setTitle("${s.name}: accesso con codice")
                .setMessage("Codice: ${start.userCode}\n\n${login.help}\n\nIn attesa della conferma…")
                .setPositiveButton("Apri pagina", null)
                .setNeutralButton("Copia codice", null)
                .setNegativeButton("Annulla", null)
                .setCancelable(false)
                .create()
            var waiting: kotlinx.coroutines.Job? = null
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(start.url))) }
                }
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("codice", start.userCode))
                    Toast.makeText(this@MainActivity, "Codice copiato", Toast.LENGTH_SHORT).show()
                }
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                    waiting?.cancel()
                    dialog.dismiss()
                }
            }
            dialog.show()
            waiting = launch {
                var interval = start.intervalSeconds
                try {
                    while (Instant.now().isBefore(start.expiresAt)) {
                        kotlinx.coroutines.delay(interval * 1000)
                        when (val r = login.poll(http, start)) {
                            DevicePoll.Pending -> Unit
                            DevicePoll.SlowDown -> interval += 5
                            is DevicePoll.Done -> {
                                dialog.dismiss()
                                // rev. 7 (M2): cifratura sull'I/O, non annullabile
                                if (!salvaCredenzialeSuIo({ store.setCredential(s.id, r.credential) }) { credenzialeNonSalvata() }) return@launch
                                Toast.makeText(this@MainActivity, "${s.name}: accesso fatto", Toast.LENGTH_SHORT).show()
                                refresh()
                                return@launch
                            }
                        }
                    }
                    dialog.dismiss()
                    Toast.makeText(this@MainActivity, "Il codice è scaduto: riprova.", Toast.LENGTH_LONG).show()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    dialog.dismiss()
                    Toast.makeText(this@MainActivity, e.message ?: "Accesso non riuscito", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun askCredential(s: Service) {
        val input = EditText(this).apply {
            hint = s.pasteLabel
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("${s.name}: incolla ${s.pasteLabel}")
            .setMessage(s.pasteHelp)
            .setView(input)
            .setPositiveButton("Salva") { _, _ ->
                val value = input.text.toString().trim()
                if (value.length < 10) {
                    Toast.makeText(this, "Il valore sembra troppo corto", Toast.LENGTH_LONG).show()
                } else scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    // rev. 7 (M2, D43): cifratura sull'I/O; finisce anche se la schermata si chiude, refresh() solo se c'è
                    if (salvaCredenzialeSuIo({ store.setCredential(s.id, value) }) { credenzialeNonSalvata() }) refresh()
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    /** Revisione N5: la cifratura è fallita anche dopo i tentativi; l'app resta aperta e si può riprovare. */
    private fun credenzialeNonSalvata() {
        Toast.makeText(this, CREDENTIAL_SAVE_FAILED_TEXT, Toast.LENGTH_LONG).show()
    }

    private fun remove(s: Service) {
        AlertDialog.Builder(this)
            .setTitle("Cancellare la credenziale di ${s.name}?")
            .setMessage("L'app la dimentica. Per smettere solo di controllarlo, togli invece la spunta «Controlla ${s.name}».")
            .setPositiveButton("Cancella") { _, _ ->
                store.setCredential(s.id, null)
                UsageWidget.updateAll(this)
                render()
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    // ---------- mini-grafico (mod. 61) ----------

    /** Legge lo storico una volta (fuori dal thread principale) e disegna i mini-grafici con almeno 3 punti. */
    private fun loadSparks(now: Instant) {
        val targets = sparkTargets.toList()
        sparkTargets.clear()
        sparkJob?.cancel()
        if (targets.isEmpty()) return
        val w56 = dp(56)
        val h18 = dp(18)
        val stroke = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1.5f, resources.displayMetrics)
        sparkJob = scope.launch {
            val drawn = kotlinx.coroutines.withContext(Dispatchers.IO) {
                val points = Storico.punti(applicationContext)
                targets.mapNotNull { (view, w) ->
                    val series = sparkSeries(points, w, now)
                    if (series.isEmpty()) return@mapNotNull null
                    val (start, end) = sparkRange(series, w, now)
                    Triple(view, sparkBitmap(w56, h18, series, start, end, ringColor(w.utilization), stroke), sparkDescription(series))
                }
            }
            for ((view, bmp, description) in drawn) {
                view.setImageBitmap(bmp)
                view.contentDescription = description
                view.visibility = View.VISIBLE
            }
        }
    }

    // ---------- più account (mod. 20 e 60) ----------

    /**
     * Sotto i link del servizio: gli account in più (titolo, errore, «Incolla», «Codice», «Rinomina», «Togli») e
     * «Aggiungi account». Le loro righe sono già sopra, nella sezione del servizio, con il nome davanti (D18).
     */
    private fun accountRows(s: Service, hasMain: Boolean, errors: Map<String, String>) {
        val all = ContiPrefs.list(this)
        val mine = all.filter { it.service == s.id }
        for (acc in mine) {
            val a = AccountService(s, acc, applicationContext)
            servicesBox.addView(text("Account «${acc.name}»", 15f, bold = true).apply { setPadding(0, dp(12), 0, 0) })
            if (!store.hasCredential(a.id)) {
                servicesBox.addView(text("Non configurato: incolla la credenziale.", 13f, dim = 0.7f))
            } else if (store.isEnabled(s.id)) {
                errors[a.id]?.let { servicesBox.addView(text("⚠ $it", 13f).apply { setPadding(0, dp(4), 0, 0) }) }
            }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, 0) }
            row.addView(smallButton("Incolla") { protetto { askCredential(a) } })
            a.deviceLogin?.let { login -> row.addView(smallButton(login.buttonLabel) { protetto { deviceLogin(a, login) } }) }
            row.addView(smallButton("Rinomina") { renameAccount(acc) })
            row.addView(smallButton("Togli") { protetto { removeAccount(a) } })
            servicesBox.addView(row)
        }
        val canAdd = hasMain && nextAccountNumber(all, s.id) != null
        if (canAdd) servicesBox.addView(button("Aggiungi account") { protetto { addAccount(s) } })
        if (canAdd || mine.isNotEmpty()) {
            servicesBox.addView(text("Gli account in più si collegano con «Incolla» (o «Codice»): «Accedi» vale solo per il principale.",
                12f, dim = 0.6f))
        }
    }

    /** Nome dell'account, poi subito «Incolla». Al massimo MAX_ACCOUNTS account per servizio, compreso il principale. */
    private fun addAccount(s: Service) {
        val input = EditText(this).apply {
            hint = "es. Lavoro"
            setSingleLine()
            filters = arrayOf(android.text.InputFilter.LengthFilter(20))
        }
        AlertDialog.Builder(this)
            .setTitle("${s.name}: nome dell'account")
            .setMessage("Un nome per riconoscerlo, da 1 a 20 caratteri, senza : ; , =")
            .setView(input)
            .setPositiveButton("Avanti") { _, _ ->
                val name = input.text.toString().trim()
                val list = ContiPrefs.list(this)
                val n = nextAccountNumber(list, s.id)
                when {
                    !ExtraAccount.validName(name) ->
                        Toast.makeText(this, "Nome dell'account: da 1 a 20 caratteri, senza : ; , =", Toast.LENGTH_LONG).show()
                    list.any { it.service == s.id && it.name.equals(name, ignoreCase = true) } ->
                        Toast.makeText(this, "C'è già un account «$name» per ${s.name}", Toast.LENGTH_LONG).show()
                    n == null ->
                        Toast.makeText(this, "Al massimo $MAX_ACCOUNTS account per servizio (compreso il principale)", Toast.LENGTH_LONG).show()
                    else -> {
                        val acc = ExtraAccount(s.id, n, name)
                        // Un resto di un account tolto con lo stesso numero non deve passare al nuovo.
                        if (store.hasCredential(accountId(s.id, n))) store.setCredential(accountId(s.id, n), null)
                        ContiPrefs.save(this, list + acc)
                        render()
                        askCredential(AccountService(s, acc, applicationContext))
                    }
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    /**
     * Solo il nome cambia (credenziale, storico e stato restano); le righe lo mostrano dal prossimo controllo, i widget
     * 2×2 legati all'account subito.
     */
    private fun renameAccount(acc: ExtraAccount) {
        val input = EditText(this).apply {
            setText(acc.name)
            setSingleLine()
            filters = arrayOf(android.text.InputFilter.LengthFilter(20))
        }
        AlertDialog.Builder(this)
            .setTitle("Rinomina l'account «${acc.name}»")
            .setView(input)
            .setPositiveButton("Salva") { _, _ ->
                val name = input.text.toString().trim()
                val list = ContiPrefs.list(this)
                when {
                    !ExtraAccount.validName(name) ->
                        Toast.makeText(this, "Nome dell'account: da 1 a 20 caratteri, senza : ; , =", Toast.LENGTH_LONG).show()
                    list.any { it.service == acc.service && it.n != acc.n && it.name.equals(name, ignoreCase = true) } ->
                        Toast.makeText(this, "C'è già un account «$name»", Toast.LENGTH_LONG).show()
                    else -> {
                        ContiPrefs.save(this, list.map { if (it.service == acc.service && it.n == acc.n) it.copy(name = name) else it })
                        // I widget 2×2 legati all'account prendono il nome nuovo: non dicono «Account cambiato».
                        RingConfig.renameAccount(this, accountId(acc.service, acc.n), acc.name, name)
                        UsageWidget.updateAll(this)
                        refresh()
                    }
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    /** «Togli»: dimentica credenziale, cache e righe dell'account; il principale e gli altri account restano. */
    private fun removeAccount(a: AccountService) {
        AlertDialog.Builder(this)
            .setTitle("Togliere l'account «${a.acc.name}» di ${a.base.name}?")
            .setMessage("L'app dimentica la sua credenziale e le sue righe.")
            .setPositiveButton("Togli") { _, _ ->
                store.setCredential(a.id, null)   // toglie anche cache, errore e righe dell'account (windowOwner)
                ContiPrefs.save(this, ContiPrefs.list(this).filter { accountId(it.service, it.n) != a.id })
                UsageChecker.forgetAccount(applicationContext, a.id)   // stato, storico, notifiche e coda: il numero riparte da zero
                RingConfig.forgetAccount(this, a.id)   // i widget 2×2 legati all'account tornano a chiedere la scelta
                UsageWidget.updateAll(this)
                render()
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    // ---------- credenziali protette (mod. 29) ----------

    /**
     * Esegue [azione] se la protezione è spenta o già sbloccata; altrimenti chiede impronta o PIN. Senza blocco
     * schermo (tolto dopo averla accesa) la protezione non può funzionare: si spegne (anche la casella), l'azione
     * parte e lo si dice.
     */
    private fun protetto(azione: () -> Unit) {
        if (!CredenzialiProtette.on(this) || CredenzialiProtette.unlocked()) {
            azione()
            return
        }
        if (protezioneDaSpegnere(CredenzialiProtette.on(this), CredenzialiProtette.deviceSecure(this))) {
            // Blocco schermo tolto dopo averla accesa: la protezione si spegne, anche nella casella.
            CredenzialiProtette.setOn(this, false)
            protezioneBox?.isChecked = false
            Toast.makeText(this, "Nessun blocco schermo: la protezione con impronta o PIN è stata spenta", Toast.LENGTH_LONG).show()
            azione()
            return
        }
        CredenzialiProtette.richiedi(this) {
            CredenzialiProtette.unlockedUntil = Long.MAX_VALUE   // fino a onStop
            azione()
        }
    }

    /** Accendere vuole un blocco schermo; spegnere chiede la conferma (altrimenti basterebbe togliere la spunta). */
    private fun cambiaProtezione(box: CheckBox, on: Boolean) {
        if (on == CredenzialiProtette.on(this)) return
        if (on) {
            if (!CredenzialiProtette.deviceSecure(this)) {
                Toast.makeText(this, "Imposta un blocco schermo nel telefono per usare la protezione", Toast.LENGTH_LONG).show()
                box.isChecked = false
                return
            }
            CredenzialiProtette.setOn(this, true)
            Toast.makeText(this, "Credenziali protette con impronta o PIN", Toast.LENGTH_SHORT).show()
        } else {
            box.isChecked = true   // resta accesa finché non arriva la conferma
            protetto {
                CredenzialiProtette.setOn(this, false)
                box.isChecked = false
            }
        }
    }

    // ---------- aggiornamenti (mod. 35) ----------

    private fun showUpdateStatus(info: UpdateInfo?) {
        var s = try {
            "Versione installata: ${Updater.installedVersionName(this)} (build ${Updater.installedVersionCode(this)})"
        } catch (e: Exception) {
            "Versione installata: sconosciuta"
        }
        if (info != null) s += "\nDisponibile: ${info.versionName} (build ${info.versionCode})"
        updateText.text = s
    }

    /**
     * Legge update-android.json. [silent]: nessun messaggio se non c'è niente di nuovo o la rete manca.
     * [offer]: mostra sempre la finestra; [offerUnseen]: la mostra se per quella versione non è mai apparsa.
     */
    private fun checkUpdate(silent: Boolean, offer: Boolean = !silent, offerUnseen: Boolean = true) {
        scope.launch {
            try {
                val info = Updater.check(applicationContext, notify = false)
                showUpdateStatus(info)
                if (info == null) {
                    if (!silent) Toast.makeText(this@MainActivity, "Hai già l'ultima versione", Toast.LENGTH_SHORT).show()
                } else if (offer || (offerUnseen && Updater.dialogPending(applicationContext, info))) {
                    offerUpdate(info)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!silent) {
                    Toast.makeText(this@MainActivity, "Controllo non riuscito: ${e.message ?: e.javaClass.simpleName}",
                        Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun offerUpdate(info: UpdateInfo) {
        if (isFinishing || isDestroyed) return
        Updater.markDialogShown(applicationContext, info)
        if (Updater.installedNeedsReinstall(this)) {
            showReinstallNeeded(info)
            return
        }
        val notes = if (info.notes.isBlank()) "" else "\n${info.notes}"
        AlertDialog.Builder(this)
            .setTitle("Nuova versione di UsageAI")
            .setMessage(
                "Versione ${info.versionName} (build ${info.versionCode}).$notes\n\n" +
                    "L'APK viene scaricato da GitHub e controllato: SHA-256 uguale a quello pubblicato e firma con " +
                    "la chiave segreta di UsageAI, la stessa dell'app installata (scarta file corrotti, sbagliati o " +
                    "contraffatti). Poi Android chiede di installarlo. Dati e credenziali restano."
            )
            .setPositiveButton("Installa") { _, _ -> installUpdate(info) }
            .setNegativeButton("Più tardi", null)
            .show()
    }

    /**
     * Le installazioni firmate con la vecchia chiave di prova (debug.keystore) non si aggiornano sopra:
     * Android rifiuta una firma diversa. Serve una reinstallazione manuale, una volta sola.
     */
    private fun showReinstallNeeded(info: UpdateInfo) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("Reinstallazione necessaria (una volta sola)")
            .setMessage(
                "È uscita la versione ${info.versionName} (build ${info.versionCode}), firmata con la nuova chiave " +
                    "segreta di UsageAI. Questa copia è firmata con la vecchia chiave di prova, quindi Android non " +
                    "installa l'aggiornamento sopra.\n\nPer passare alla nuova firma: disinstalla UsageAI, poi scarica " +
                    "e installa UsageAI.apk dalla release «Ultima build». Impostazioni e credenziali andranno " +
                    "reinserite. Dopo, gli aggiornamenti tornano a funzionare dall'app."
            )
            .setPositiveButton("Apri la release") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASE_PAGE)))
                } catch (e: Exception) {
                    Toast.makeText(this, RELEASE_PAGE, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Più tardi", null)
            .show()
    }

    /** Solo da un pulsante nell'app: scarica, controlla (SHA-256 e firma) e passa l'APK all'installatore. */
    private fun installUpdate(info: UpdateInfo) {
        if (Updater.installedNeedsReinstall(this)) {
            showReinstallNeeded(info)
            return
        }
        if (!packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this)
                .setTitle("Permesso necessario")
                .setMessage(
                    "Per installare l'aggiornamento consenti a UsageAI di installare app sconosciute, poi torna qui, " +
                        "premi «Controlla aggiornamenti» e di nuovo «Installa»."
                )
                .setPositiveButton("Apri impostazioni") { _, _ ->
                    try {
                        startActivity(
                            Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                        )
                    } catch (e: Exception) {
                        Toast.makeText(this, "Impostazione non trovata: cercala in Android → App → UsageAI.", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("Annulla", null)
                .show()
            return
        }
        Toast.makeText(this, "Scarico l'aggiornamento…", Toast.LENGTH_LONG).show()
        scope.launch {
            try {
                val file = Updater.download(applicationContext, info)
                Updater.install(applicationContext, file)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Aggiornamento non riuscito")
                        .setMessage(e.message ?: Updater.MSG_DOWNLOAD)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    // ---------- prossimi reset (mod. 49) ----------

    /** Sezione «Prossimi reset» sotto i servizi: gruppi per giorno in grassetto, righe grigie. Vuota → niente sezione. */
    private fun showUpcomingResets(windows: List<UsageWindow>, now: Instant) {
        prossimiBox.removeAllViews()
        val groups = upcomingResets(windows, now)
        if (groups.isEmpty()) return
        prossimiBox.addView(section("Prossimi reset"))
        for ((day, rows) in groups) {
            prossimiBox.addView(text(day, 14f, bold = true).apply { setPadding(0, dp(6), 0, 0) })
            rows.forEach { prossimiBox.addView(text(it.text, 13f, dim = 0.7f)) }
        }
    }

    // ---------- registro diagnostico (mod. 41) ----------

    /** Copia il registro con un'intestazione (versione dell'app e di Android) per chi deve leggerlo. */
    private fun copyDiagLog() {
        val count = DiagLog.count(this)
        if (count == 0) {
            Toast.makeText(this, "Registro vuoto", Toast.LENGTH_SHORT).show()
            return
        }
        val app = try {
            "UsageAI ${Updater.installedVersionName(this)} (build ${Updater.installedVersionCode(this)})"
        } catch (e: Exception) {
            "UsageAI"
        }
        val header = "$app · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Registro UsageAI", header + "\n" + DiagLog.text(this)))
        Toast.makeText(this, "Registro copiato ($count righe)", Toast.LENGTH_SHORT).show()
    }

    private fun clearDiagLog() {
        DiagLog.clear(this)
        Toast.makeText(this, "Registro cancellato", Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_LOGIN = 10
    }
}
