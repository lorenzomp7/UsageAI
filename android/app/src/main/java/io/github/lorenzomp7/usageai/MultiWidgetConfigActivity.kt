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
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Configurazione di un widget «più servizi» (mod. 62 e 63): aspetto e servizi da mostrare.
 * Si apre quando il widget viene aggiunto (APPWIDGET_CONFIGURE) e con pressione lunga → Modifica.
 */
class MultiWidgetConfigActivity : Activity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private lateinit var store: Store
    private var look = WidgetLook.RING
    private var auto = true
    private var count = 1
    /** Servizi scelti, nell'ordine in cui sono stati spuntati. */
    private val chosen = mutableListOf<String>()
    private val checkBoxes = mutableMapOf<String, CheckBox>()
    private val serviceNames = mutableMapOf<String, String>()
    private lateinit var countGroup: RadioGroup
    private lateinit var servicesBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Se l'utente esce senza confermare, il widget non viene aggiunto.
        setResult(RESULT_CANCELED)
        widgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // L'attività è esportata: accetto solo id che appartengono a un widget «più servizi» di questa app.
        val info = if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) null
        else AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)
        if (info == null || info.provider != ComponentName(this, MultiWidget::class.java)) {
            finish()
            return
        }
        store = Store(this)
        setContentView(buildUi(savedInstanceState))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_LOOK, look.id)
        outState.putBoolean(STATE_AUTO, auto)
        outState.putInt(STATE_COUNT, count)
        outState.putStringArrayList(STATE_CHOSEN, ArrayList(chosen))
    }

    // ---------- mattoncini dell'interfaccia (come RingWidgetConfigActivity) ----------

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
        col.addView(text("Widget con più servizi", 24f, bold = true))

        val savedSpec = MultiConfig.spec(this, widgetId)
        // mod. 60: anche gli account in più, subito dopo il loro servizio («Claude · Lavoro»)
        val accounts = Conti.servizi(this)
        val services = SERVICES.flatMap { s -> listOf(s) + accounts.filter { accountBase(it.id) == s.id } }
            .filter { store.isEnabled(it.id) && store.hasCredential(it.id) }
        if (services.isEmpty()) {
            val explanation = if (savedSpec == null) {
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

        // Scelta iniziale: quella in corso prima di una rotazione, poi quella salvata, poi i default.
        val start = savedSpec ?: MultiSpec()
        if (saved != null) {
            look = WidgetLook.of(saved.getString(STATE_LOOK))
            auto = saved.getBoolean(STATE_AUTO, true)
            count = saved.getInt(STATE_COUNT, 1)
            chosen += saved.getStringArrayList(STATE_CHOSEN).orEmpty()
        } else {
            look = start.look
            auto = start.auto
            count = start.count
            chosen += start.services
        }

        // ---- Aspetto (mod. 62) ----
        col.addView(section("Aspetto"))
        val lookGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val lookIds = mutableMapOf<Int, WidgetLook>()
        for (l in WidgetLook.values()) {
            val rb = radio(l.label)
            lookIds[rb.id] = l
            lookGroup.addView(rb)
            if (l == look) rb.isChecked = true
        }
        lookGroup.setOnCheckedChangeListener { _, checkedId -> lookIds[checkedId]?.let { look = it } }
        col.addView(lookGroup)

        // ---- Cosa mostrare ----
        col.addView(section("Cosa mostrare"))
        // Le due modalità hanno sotto le proprie scelte: niente RadioGroup, l'esclusione la tengo io.
        val autoRadio = radio("I più critici, scelti da UsageAI")
        val chosenRadio = radio("Servizi scelti da te (fino a 4)")
        col.addView(autoRadio)

        // Quanti dei più critici (mod. 63): 1 come il 2×2, 3 o 4 per le varianti 4×1 e 4×2.
        countGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            setPadding(dp(32), 0, 0, dp(4))
        }
        val countIds = mutableMapOf<Int, Int>()
        for ((n, label) in listOf(1 to "1 servizio", 3 to "3 servizi", 4 to "4 servizi")) {
            val rb = radio(label)
            countIds[rb.id] = n
            countGroup.addView(rb)
            if (n == count) rb.isChecked = true
        }
        countGroup.setOnCheckedChangeListener { _, checkedId -> countIds[checkedId]?.let { count = it } }
        col.addView(countGroup)
        col.addView(text("Con 3 o 4 servizi i disegni stanno in fila nel 4×1, su due righe se allarghi il widget in altezza (4×2).",
            12f, dim = 0.6f).apply { setPadding(dp(32), 0, 0, dp(4)) })

        col.addView(chosenRadio)

        servicesBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(32), 0, 0, 0)
        }
        // Servizi configurati e accesi; uno scelto prima e ora spento resta in elenco, segnato, per poterlo togliere.
        val accountNames = ContiPrefs.list(this).associate { accountId(it.service, it.n) to "${PROVIDER_NAMES[it.service] ?: it.service} · ${it.name}" }
        val options = services.map { it.id to it.name } +
            chosen.filter { c -> services.none { it.id == c } }.map { it to "${accountNames[it] ?: PROVIDER_NAMES[it] ?: it} (spento)" }
        for ((sid, name) in options) {
            serviceNames[sid] = name
            val cb = CheckBox(this).apply {
                isSaveEnabled = false
                isChecked = sid in chosen
                setOnCheckedChangeListener { box, checked -> onServiceToggled(sid, checked, box as CheckBox) }
            }
            checkBoxes[sid] = cb
            servicesBox.addView(cb)
        }
        servicesBox.addView(text("L'ordine nel widget è quello in cui li spunti.", 12f, dim = 0.6f))
        col.addView(servicesBox)
        refreshServiceLabels()

        autoRadio.isChecked = auto
        chosenRadio.isChecked = !auto
        applyMode()
        autoRadio.setOnCheckedChangeListener { _, checked ->
            if (checked) { auto = true; chosenRadio.isChecked = false; applyMode() }
        }
        chosenRadio.setOnCheckedChangeListener { _, checked ->
            if (checked) { auto = false; autoRadio.isChecked = false; applyMode() }
        }

        val confirmLabel = if (savedSpec != null) "Salva" else "Aggiungi"
        col.addView(button(confirmLabel) { confirm() }.apply {
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(16)
            layoutParams = lp
        })
        col.addView(text("Un tocco sul widget aggiorna i valori. Per cambiarlo: pressione lunga → Modifica.", 12f, dim = 0.6f)
            .apply { setPadding(0, dp(12), 0, 0) })
        return ScrollView(this).apply { addView(col) }
    }

    /** Numeri attivi solo con «i più critici», caselle dei servizi solo con «scelti da te». */
    private fun applyMode() {
        for (i in 0 until countGroup.childCount) countGroup.getChildAt(i).isEnabled = auto
        servicesBox.visibility = if (auto) View.GONE else View.VISIBLE
    }

    private fun onServiceToggled(sid: String, checked: Boolean, box: CheckBox) {
        if (checked && sid !in chosen) {
            if (chosen.size >= MAX_SERVICES) {
                box.isChecked = false
                Toast.makeText(this, TOAST_RANGE, Toast.LENGTH_SHORT).show()
                return
            }
            chosen += sid
        } else if (!checked) {
            chosen -= sid
        }
        refreshServiceLabels()
    }

    /** «Claude (1°)»: il numero dice il posto nel widget. */
    private fun refreshServiceLabels() {
        for ((sid, cb) in checkBoxes) {
            val pos = chosen.indexOf(sid)
            val name = serviceNames[sid] ?: sid
            cb.text = if (pos >= 0) "$name (${pos + 1}°)" else name
        }
    }

    private fun confirm() {
        if (!auto && chosen.size !in 1..MAX_SERVICES) {
            Toast.makeText(this, TOAST_RANGE, Toast.LENGTH_SHORT).show()
            return
        }
        val spec = if (auto) MultiSpec(look = look, auto = true, count = count)
        else MultiSpec(look = look, auto = false, count = count, services = chosen.toList())
        MultiConfig.save(this, widgetId, spec)
        MultiWidget.render(this, AppWidgetManager.getInstance(this), widgetId)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        finish()
    }

    private companion object {
        const val MAX_SERVICES = 4
        const val TOAST_RANGE = "Scegli da 1 a 4 servizi"
        const val STATE_LOOK = "multi_look"
        const val STATE_AUTO = "multi_auto"
        const val STATE_COUNT = "multi_count"
        const val STATE_CHOSEN = "multi_chosen"
    }
}
