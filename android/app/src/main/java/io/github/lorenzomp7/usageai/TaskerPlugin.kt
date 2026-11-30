package io.github.lorenzomp7.usageai

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.Instant

/**
 * Costanti del Locale Developer Platform, il sistema di plugin usato da Tasker (mod. 28). Valori controllati
 * sul sorgente ufficiale: twofortyfouram/android-plugin-api-for-locale, com/twofortyfouram/locale/api/Intent.java.
 */
object LocaleApi {
    const val ACTION_EDIT_CONDITION = "com.twofortyfouram.locale.intent.action.EDIT_CONDITION"
    const val ACTION_QUERY_CONDITION = "com.twofortyfouram.locale.intent.action.QUERY_CONDITION"
    const val ACTION_REQUEST_QUERY = "com.twofortyfouram.locale.intent.action.REQUEST_QUERY"
    const val EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE"
    const val EXTRA_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB"
    const val EXTRA_ACTIVITY = "com.twofortyfouram.locale.intent.extra.ACTIVITY"
    const val RESULT_CONDITION_SATISFIED = 16
    const val RESULT_CONDITION_UNSATISFIED = 17
    const val RESULT_CONDITION_UNKNOWN = 18

    // Chiavi del bundle salvato da Tasker: solo testi e un intero, nessun dato sensibile.
    const val KEY_SERVICE = "usageai_service"
    const val KEY_WINDOW = "usageai_window"
    const val KEY_WINDOW_LABEL = "usageai_window_label"
    const val KEY_THRESHOLD = "usageai_threshold"

    /** Condizione dal bundle di Tasker. Ingresso non fidato: solo getString/getInt, dentro try; null se non valida. */
    fun conditionOf(bundle: Bundle?): TaskerCondition? = try {
        if (bundle == null) null
        else conditionFromValues(bundle.getString(KEY_SERVICE), bundle.getString(KEY_WINDOW),
            bundle.getString(KEY_WINDOW_LABEL), bundle.getInt(KEY_THRESHOLD, 0))
    } catch (e: Exception) {
        null
    }

    fun bundleOf(c: TaskerCondition): Bundle = Bundle().apply {
        putString(KEY_SERVICE, c.service)
        putString(KEY_WINDOW, c.windowKey)
        putString(KEY_WINDOW_LABEL, c.windowLabel)
        putInt(KEY_THRESHOLD, c.threshold)
    }
}

/**
 * Schermata di modifica della condizione «UsageAI · servizio oltre X%», aperta da Tasker (EDIT_CONDITION):
 * servizio, finestra (o «la più critica») e soglia. È esportata: mostra solo servizi e finestre, mai credenziali.
 */
class TaskerConditionActivity : Activity() {
    private lateinit var store: Store
    private lateinit var windowGroup: RadioGroup
    private lateinit var thresholdField: EditText
    private val serviceIds = mutableMapOf<Int, String>()
    private val windowChoices = mutableMapOf<Int, Pair<String, String>>()   // id → (chiave, etichetta)
    private var chosenService: String? = null
    private var chosenWindow: Pair<String, String> = TaskerCondition.ANY to ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Se si esce senza salvare, Tasker non cambia nulla.
        setResult(RESULT_CANCELED)
        store = Store(this)
        val old: TaskerCondition? = try {
            LocaleApi.conditionOf(intent?.getBundleExtra(LocaleApi.EXTRA_BUNDLE))
        } catch (e: Exception) {
            null
        }
        setContentView(buildUi(old))
    }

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
    }

    private fun buildUi(old: TaskerCondition?): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }
        col.addView(text("Servizio oltre X%", 24f, bold = true))
        if (!BarraPrefs.taskerOn(this)) {
            col.addView(text("L'integrazione è spenta: finché non la accendi in UsageAI (Barra di stato, notifica fissa e " +
                "Tasker) la condizione risulta sconosciuta.", 13f, dim = 0.8f).apply { setPadding(0, dp(8), 0, 0) })
        }
        val services = SERVICES.filter { store.isEnabled(it.id) && store.hasCredential(it.id) }
        if (services.isEmpty()) {
            col.addView(text("Nessun servizio è configurato e attivo in UsageAI: configurane uno, poi torna qui.", 15f)
                .apply { setPadding(0, dp(16), 0, dp(8)) })
            col.addView(button("Annulla") { finish() })
            return ScrollView(this).apply { addView(col) }
        }

        col.addView(section("Servizio"))
        val initial: String = old?.service?.takeIf { s -> services.any { it.id == s } } ?: services.first().id
        val serviceGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        for (s in services) {
            val rb = radio(s.name)
            serviceIds[rb.id] = s.id
            serviceGroup.addView(rb)
            if (s.id == initial) rb.isChecked = true
        }
        col.addView(serviceGroup)

        col.addView(section("Finestra"))
        windowGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        col.addView(windowGroup)
        chosenService = initial
        if (old != null && old.service == initial) fillWindows(initial, old.windowKey, old.windowLabel)
        else fillWindows(initial, TaskerCondition.ANY, "")

        serviceGroup.setOnCheckedChangeListener { _, checkedId ->
            val sid = serviceIds[checkedId] ?: return@setOnCheckedChangeListener
            chosenService = sid
            fillWindows(sid, TaskerCondition.ANY, "")
        }
        windowGroup.setOnCheckedChangeListener { _, checkedId ->
            val choice = windowChoices[checkedId] ?: return@setOnCheckedChangeListener
            chosenWindow = choice
        }

        col.addView(section("Soglia (%)"))
        thresholdField = EditText(this).apply {
            setText((old?.threshold ?: 80).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
        }
        col.addView(thresholdField)
        col.addView(text("La condizione è vera quando la finestra arriva alla soglia; dopo il reset torna falsa.",
            12f, dim = 0.6f))

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(button("Salva") { save() })
        buttons.addView(button("Annulla") { finish() })
        col.addView(buttons)
        return ScrollView(this).apply { addView(col) }
    }

    /** «La più critica del servizio», poi le finestre con percentuale viste all'ultimo controllo (e quella già scelta). */
    private fun fillWindows(provider: String, selectedKey: String, selectedLabel: String) {
        windowGroup.removeAllViews()
        windowChoices.clear()
        val options = mutableListOf(TaskerCondition.ANY to "La più critica del servizio")
        store.lastWindows.filter { it.provider == provider && !it.isInfo }.distinctBy { it.key }
            .forEach { options += it.key to it.label }
        if (selectedKey != TaskerCondition.ANY && options.none { it.first == selectedKey }) {
            options += selectedKey to selectedLabel.ifBlank { selectedKey }
        }
        val selected: String = if (options.any { it.first == selectedKey }) selectedKey else TaskerCondition.ANY
        for ((key, label) in options) {
            val rb = radio(label)
            windowChoices[rb.id] = key to (if (key == TaskerCondition.ANY) "" else label)
            windowGroup.addView(rb)
            if (key == selected) {
                rb.isChecked = true
                chosenWindow = key to (if (key == TaskerCondition.ANY) "" else label)
            }
        }
    }

    private fun save() {
        val t: Int? = thresholdField.text.toString().trim().toIntOrNull()
        if (t == null || t !in 1..100) {
            Toast.makeText(this, "Soglia: da 1 a 100", Toast.LENGTH_SHORT).show()
            return
        }
        val c: TaskerCondition = conditionFromValues(chosenService, chosenWindow.first, chosenWindow.second, t) ?: return
        setResult(RESULT_OK, Intent()
            .putExtra(LocaleApi.EXTRA_BUNDLE, LocaleApi.bundleOf(c))
            .putExtra(LocaleApi.EXTRA_BLURB, conditionBlurb(c)))
        finish()
    }
}

/**
 * Risposta a Tasker (QUERY_CONDITION, broadcast ordinato): soddisfatta, non soddisfatta o sconosciuta.
 * È esportato: rivela solo «sopra o sotto la soglia», e solo con l'integrazione accesa. Mai le credenziali.
 */
class TaskerQueryReceiver : BroadcastReceiver() {
    companion object {
        /** Per tutto il processo: la stessa condizione al massimo una volta al secondo (vedi TaskerQueryLimiter). */
        private val limiter = TaskerQueryLimiter()
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != LocaleApi.ACTION_QUERY_CONDITION) return
        // Tasker chiede con un broadcast ordinato: in uno non ordinato la risposta non arriverebbe a nessuno,
        // quindi niente valutazione (vale «sconosciuta») e niente resultCode, che lì Android rifiuta.
        if (!isOrderedBroadcast) return
        resultCode = try {
            answer(context, intent)
        } catch (e: Exception) {
            LocaleApi.RESULT_CONDITION_UNKNOWN
        }
    }

    private fun answer(context: Context, intent: Intent): Int {
        if (!BarraPrefs.taskerOn(context)) return LocaleApi.RESULT_CONDITION_UNKNOWN
        val c: TaskerCondition = LocaleApi.conditionOf(intent.getBundleExtra(LocaleApi.EXTRA_BUNDLE))
            ?: return LocaleApi.RESULT_CONDITION_UNKNOWN
        val now: Instant = Instant.now()
        return limiter.answer(c, now.toEpochMilli()) {
            when (conditionSatisfied(c, Store(context).lastWindows, now)) {
                true -> LocaleApi.RESULT_CONDITION_SATISFIED
                false -> LocaleApi.RESULT_CONDITION_UNSATISFIED
                null -> LocaleApi.RESULT_CONDITION_UNKNOWN
            }
        } ?: LocaleApi.RESULT_CONDITION_UNKNOWN
    }
}
