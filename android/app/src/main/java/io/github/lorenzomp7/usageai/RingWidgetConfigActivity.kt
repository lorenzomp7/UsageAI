package io.github.lorenzomp7.usageai

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView

/**
 * Scelta del servizio (o di un account in più, mod. 60) e della finestra per un widget ad anello (mod. 23), oppure
 * «il più critico fra tutti i servizi» (mod. 63).
 * Si apre quando il widget viene aggiunto (APPWIDGET_CONFIGURE) e con pressione lunga → Modifica.
 */
class RingWidgetConfigActivity : Activity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private lateinit var store: Store
    private lateinit var windowGroup: RadioGroup
    private lateinit var windowTitle: TextView
    private lateinit var anyNote: TextView
    /** id del RadioButton → id del servizio (RING_ANY = il più critico fra tutti) / chiave della finestra ("" = la più critica). */
    private val serviceIds = mutableMapOf<Int, String>()
    private val windowKeys = mutableMapOf<Int, String>()
    private var chosenService: String? = null
    private var chosenWindow: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Se l'utente esce senza confermare, il widget non viene aggiunto.
        setResult(RESULT_CANCELED)
        widgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // L'attività è esportata: accetto solo id che appartengono a un widget ad anello di questa app.
        val info = if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) null
        else AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)
        if (info == null || info.provider != ComponentName(this, RingWidget::class.java)) {
            finish()
            return
        }
        store = Store(this)
        setContentView(buildUi(savedInstanceState))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        chosenService?.let { outState.putString(STATE_SERVICE, it) }
        outState.putString(STATE_WINDOW, chosenWindow)
    }

    // ---------- mattoncini dell'interfaccia (come MainActivity) ----------

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(s: String, sizeSp: Float = 15f, bold: Boolean = false, dim: Float = 1f) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        alpha = dim
    }

    private fun section(title: String) = text(title, 18f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun radio(label: String) = RadioButton(this).apply {
        id = View.generateViewId()
        text = label
        // Lo stato della scelta lo conservo io in onSaveInstanceState (gli id cambiano a ogni creazione).
        isSaveEnabled = false
    }

    private fun buildUi(saved: Bundle?): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }
        col.addView(text("Widget ad anello", 24f, bold = true))

        val savedService = RingConfig.provider(this, widgetId)
        // mod. 60: servizi accesi con credenziale e, subito dopo ognuno, i suoi account in più («Claude · Lavoro»).
        val services: List<Pair<String, String>> =
            ringChoices(SERVICES.filter { store.isEnabled(it.id) }.map { it.id to it.name }, ContiPrefs.list(this), store::hasCredential)
        if (services.isEmpty()) {
            val explanation = if (savedService == null) {
                "Nessun servizio è configurato e attivo in UsageAI, quindi il widget non viene aggiunto. " +
                    "Configura o accendi un servizio in UsageAI, poi aggiungi di nuovo il widget."
            } else {
                "Nessun servizio è configurato e attivo in UsageAI: il widget resta com'è. " +
                    "Configura o accendi un servizio in UsageAI, poi torna qui con pressione lunga sul widget → Modifica."
            }
            col.addView(text(explanation, 15f).apply { setPadding(0, dp(16), 0, dp(8)) })
            col.addView(button("Apri UsageAI") {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                finish()
            })
            col.addView(button("Annulla") { finish() })
            return ScrollView(this).apply { addView(col) }
        }

        // Scelta iniziale: quella in corso prima di una rotazione, poi quella salvata, poi il primo servizio.
        // La prima voce (mod. 63) è «il più critico fra tutti i servizi».
        val restoredService = saved?.getString(STATE_SERVICE)
        val choices = listOf(RING_ANY to "Il più critico fra tutti i servizi") + services
        val initial = choices.firstOrNull { it.first == restoredService }?.first
            ?: choices.firstOrNull { it.first == savedService }?.first
            ?: services.first().first
        val initialWindow = when {
            restoredService == initial -> saved?.getString(STATE_WINDOW) ?: ""
            savedService == initial -> RingConfig.window(this, widgetId)
            else -> ""
        }

        col.addView(section("Scegli il servizio"))
        val serviceGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        for ((sid, label) in choices) {
            val rb = radio(label)
            serviceIds[rb.id] = sid
            serviceGroup.addView(rb)
            if (sid == initial) rb.isChecked = true
        }
        col.addView(serviceGroup)

        windowTitle = section("Quale finestra")
        col.addView(windowTitle)
        anyNote = text("Mostra sempre la finestra più critica, di qualunque servizio.", 13f, dim = 0.8f)
            .apply { setPadding(0, dp(12), 0, 0) }
        col.addView(anyNote)
        windowGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        col.addView(windowGroup)
        chosenService = initial
        fillWindows(initial, initialWindow)

        serviceGroup.setOnCheckedChangeListener { _, checkedId ->
            val sid = serviceIds[checkedId] ?: return@setOnCheckedChangeListener
            chosenService = sid
            fillWindows(sid, "")
        }
        windowGroup.setOnCheckedChangeListener { _, checkedId ->
            val key = windowKeys[checkedId] ?: return@setOnCheckedChangeListener
            chosenWindow = key
        }

        val confirmLabel = if (savedService != null) "Salva" else "Aggiungi"
        col.addView(button(confirmLabel) { confirm() }.apply {
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(16)
            layoutParams = lp
        })
        col.addView(text("Un tocco sul widget aggiorna i valori. Per cambiarlo: pressione lunga → Modifica.", 12f, dim = 0.6f)
            .apply { setPadding(0, dp(12), 0, 0) })
        return ScrollView(this).apply { addView(col) }
    }

    /**
     * Prima «la più critica», poi le finestre con percentuale viste all'ultimo controllo di quel servizio (solo il
     * principale) o di quell'account in più (windowOwner, mod. 60).
     */
    private fun fillWindows(provider: String, selectedKey: String) {
        windowGroup.removeAllViews()
        windowKeys.clear()
        // «Il più critico» (mod. 63): niente scelta della finestra, solo la nota.
        val any = provider == RING_ANY
        windowTitle.visibility = if (any) View.GONE else View.VISIBLE
        windowGroup.visibility = if (any) View.GONE else View.VISIBLE
        anyNote.visibility = if (any) View.VISIBLE else View.GONE
        if (any) {
            chosenWindow = ""
            return
        }
        val options = mutableListOf("" to "La più critica (consigliato)")
        store.lastWindows.filter { windowOwner(it) == provider && !it.isInfo }.forEach { w ->
            options += w.key to "${w.label} (${pctLabel(w.utilization)})"
        }
        val selected = if (options.any { it.first == selectedKey }) selectedKey else ""
        chosenWindow = selected
        for ((key, label) in options) {
            val rb = radio(label)
            windowKeys[rb.id] = key
            windowGroup.addView(rb)
            if (key == selected) rb.isChecked = true
        }
        if (options.size == 1) {
            windowGroup.addView(text("Le altre finestre compaiono dopo il primo controllo di questo servizio.", 12f, dim = 0.6f))
        }
    }

    private fun confirm() {
        val provider = chosenService ?: return
        // Revisione B3, punto 5: per un account in più si salva anche il nome, per accorgersi se poi cambia.
        val accountName: String? =
            if (isAccountId(provider)) ContiPrefs.list(this).firstOrNull { accountId(it.service, it.n) == provider }?.name else null
        RingConfig.save(this, widgetId, provider, chosenWindow, accountName)
        RingWidget.render(this, AppWidgetManager.getInstance(this), widgetId)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        finish()
    }

    private companion object {
        const val STATE_SERVICE = "ring_service"
        const val STATE_WINDOW = "ring_window"
    }
}
